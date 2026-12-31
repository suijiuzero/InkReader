"""Local, optional, read-only V14b evidence adapter. Does not load GOLEM, NER weights or Qwen.
Preflight pins are hashes of program files, never of books. Never writes or logs source text."""
from pathlib import Path
import atexit,json,os,queue,subprocess,sys,threading,hashlib
from collections import OrderedDict
ROOT=Path(__file__).resolve().parent
# The isolated -I worker imports only checked-in helper code from this folder.
sys.path.insert(0,str(ROOT))
from runtime_config import evidence_root,read_local_json

def location():
    p=evidence_root()
    return p if p and (p/"scene_memory_v14b.py").is_file() else None
def main():
    import contextlib,hashlib,io
    p=location()
    if not p:return
    try:
        pins=read_local_json("evidence-code-pins.json")
        if not pins or len(pins)>200:return
        if not all(isinstance(f,str) and Path(f).name==f and f.endswith(".py") and isinstance(h,str) and
                   len(h)==64 and (p/f).is_file() and not (p/f).is_symlink() and
                   (p/f).stat().st_size<=16*1024*1024 and hashlib.sha256((p/f).read_bytes()).hexdigest()==h
                   for f,h in pins.items()):return
    except (OSError,ValueError,TypeError):return
    sys.path.insert(0,str(p))
    with contextlib.redirect_stdout(io.StringIO()):
        from scene_memory_v14b import analyze
    for raw in sys.stdin.buffer:
        try:
            t=json.loads(raw)
            if not isinstance(t,str) or len(t)>1968:raise ValueError()
            with contextlib.redirect_stdout(io.StringIO()):
                rows,_=analyze(t,entities=[])
            good=[]
            if "".join(r["text"] for r in rows)!=t:raise ValueError()
            for r in rows:
                if (r.get("kind")=="D" and r.get("gender") in ("M","F")
                    and r.get("gender_reason")=="明示性别/亲属/同句主语代词"
                    and r.get("confidence") in ("高","中") and "指代" not in r.get("why","")):
                    good.append([r["start"],r["end"],r["gender"]])
            print(json.dumps(good),flush=True)
        except Exception:print("[]",flush=True)

class LocalEvidence:
    """Timeout/content changes cause abstention; serialized bounded IPC, no book is persisted."""
    def __init__(self):
        import time
        self.lock=threading.Lock();self.p=None;self.lines=None;self.down_until=0;self.time=time.monotonic;self.path=location();self.memo=OrderedDict();self.stopped=threading.Event()
        atexit.register(self.shutdown)
    def close(self):
        if self.p is not None:
            try:self.p.kill();self.p.wait(timeout=1)
            except (OSError,subprocess.TimeoutExpired):pass
            for f in (self.p.stdin,self.p.stdout):
                if f:f.close()
        self.p=None
    def shutdown(self):
        # Prevent any late HTTP thread from recreating a helper during exit.
        self.stopped.set()
        p=self.p
        if p is not None and p.poll() is None:
            try:p.kill();p.wait(timeout=3)
            except (OSError,subprocess.TimeoutExpired):pass
        with self.lock:
            self.close();self.memo.clear()

    def _start(self):
        if self.stopped.is_set():raise RuntimeError("evidence stopped")
        self.p=subprocess.Popen([sys.executable,"-I","-B","-u",str(Path(__file__).resolve()),"--worker"],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,creationflags=getattr(subprocess,"CREATE_NO_WINDOW",0),cwd=ROOT)
        output=self.p.stdout;lines=queue.Queue();self.lines=lines
        def read():
            try:
                for row in output:lines.put(row)
            finally:lines.put(b"")
        threading.Thread(target=read,daemon=True).start()
    def infer(self,text):
        if self.stopped.is_set() or not self.path or not 0<len(text)<=1968 or self.time()<self.down_until or not self.lock.acquire(timeout=.12):return ()
        try:
            if self.stopped.is_set():return ()
            key=hashlib.sha256(text.encode('utf-8')).digest()
            if key in self.memo:
                self.memo.move_to_end(key);return self.memo[key]
            if self.p is None or self.p.poll() is not None:
                self.close();self._start()
            self.p.stdin.write((json.dumps(text)+"\n").encode("ascii"));self.p.stdin.flush()
            rows=json.loads(self.lines.get(timeout=1.7))
            result=[(a,z,{"M":"male","F":"female"}[g]) for a,z,g in rows if type(a)is int and type(z)is int and 0<=a<z<=len(text) and g in ("M","F")]
            self.memo[key]=result
            if len(self.memo)>128:self.memo.popitem(last=False)
            return result
        except Exception:
            self.close();self.down_until=self.time()+30;return ()
        finally:self.lock.release()
if __name__=="__main__":main()
