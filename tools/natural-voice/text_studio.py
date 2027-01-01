"""Owner-local, explicit text-to-speech studio. No hidden work or engine fallback.
Durable verified per-job PCM chunks; source text and results stay in ignored local
runtime. Heavy inference is delegated to the existing priority-aware palette.
"""
from __future__ import annotations
from pathlib import Path
import array,hashlib,io,json,math,os,re,secrets,shutil,stat,subprocess,threading,time,wave
from datetime import datetime,timezone

MAX_TEXT=20000; MAX_JOBS=32; MAX_STORAGE=512*1024*1024
# Two copies of UTF-8 text (including JSON escapes), receipts at the shortest
# legal split, plus options and result metadata. Same budget for read/write.
MAX_JOB_BYTES = MAX_TEXT * 12 + ((MAX_TEXT // 36) + 1) * 512 + 65536
ID=re.compile(r"[a-f0-9]{32}\Z")
CHUNK_NAME=re.compile(r"part-[0-9]{5}\.wav\Z")
NOW=lambda:datetime.now(timezone.utc).isoformat()
ACTIVE=("queued","running","waiting")
STATUSES=(*ACTIVE,"cancelled","failed","completed")
class StudioRetry(Exception):
    pass
class StudioError(Exception):
    def __init__(self,message,code="invalid_request",status=400):super().__init__(message);self.code=code;self.status=status

def safe_dir(p):
    s=p.lstat();return stat.S_ISDIR(s.st_mode) and not p.is_symlink() and not (getattr(s,"st_file_attributes",0)&0x400)
def regular(p):
    s=p.lstat()
    if not stat.S_ISREG(s.st_mode) or p.is_symlink() or s.st_nlink!=1 or getattr(s,"st_file_attributes",0)&0x400:raise ValueError("unsafe studio file")
    return s
def sha_bytes(raw):return hashlib.sha256(raw).hexdigest()
def file_digest(f):
    h=hashlib.sha256();f.seek(0)
    for x in iter(lambda:f.read(1<<20),b""):h.update(x)
    f.seek(0);return h.hexdigest()
def atomic_bytes(p,raw):
    tmp=p.parent/(".write-"+secrets.token_hex(12)+".tmp")
    try:
        with tmp.open("xb") as f:f.write(raw);f.flush();os.fsync(f.fileno())
        os.replace(tmp,p)
    finally:
        try:tmp.unlink()
        except FileNotFoundError:pass
def split_text(text,cap):
    pieces=[];rest=text
    while rest:
        if len(rest)<=cap:pieces.append(rest);break
        floor=max(1,cap//2);window=rest[:cap]
        strong=[i+1 for i,c in enumerate(window) if i+1>=floor and c in "。！？；!?;\n"]
        weak=[i+1 for i,c in enumerate(window) if i+1>=floor and c in "，、：,:"]
        cut=(strong or weak or [cap])[-1];pieces.append(rest[:cut]);rest=rest[cut:]
    assert "".join(pieces)==text
    return pieces

def normalize_wave(raw):
    if not isinstance(raw,bytes) or not 44<len(raw)<=12_000_000:raise ValueError("invalid audio")
    with wave.open(io.BytesIO(raw),"rb") as w:
        hz=w.getframerate();n=w.getnframes()
        if w.getnchannels()!=1 or w.getsampwidth()!=2 or w.getcomptype()!="NONE" or not 8000<=hz<=48000 or not 1<=n<=hz*180:raise ValueError("invalid PCM")
        data=w.readframes(n)
        if len(data)!=n*2:raise ValueError("truncated PCM")
    samples=array.array("h");samples.frombytes(data)
    if max(abs(x) for x in samples)<32:raise ValueError("silent synthesis")
    if hz!=24000:
        count=round(len(samples)*24000/hz);out=array.array("h")
        for i in range(count):
            p=i*hz/24000;j=min(int(p),len(samples)-1);t=p-j
            out.append(round(samples[j]*(1-t)+samples[min(j+1,len(samples)-1)]*t))
        data=out.tobytes();n=len(out)
    b=io.BytesIO()
    with wave.open(b,"wb") as w:w.setparams((1,2,24000,0,"NONE","not compressed"));w.writeframes(data)
    return b.getvalue(),n

def get_ffmpeg():
    candidates=[]
    x=shutil.which("ffmpeg")
    if x:candidates.append(x)
    try:
        import imageio_ffmpeg
        x=imageio_ffmpeg.get_ffmpeg_exe()
        if Path(x).is_file():candidates.append(x)
    except (ImportError,OSError,RuntimeError):pass
    for x in candidates:
        try:
            p=Path(x).resolve()
            if not p.is_file():continue
            r=subprocess.run([str(p),"-version"],capture_output=True,timeout=4,creationflags=getattr(subprocess,"CREATE_NO_WINDOW",0))
            if r.returncode==0 and b"ffmpeg version" in r.stdout[:256]:return str(p)
        except (OSError,subprocess.SubprocessError):pass
    return None

class TextStudio:
    def __init__(self,root,worker,palette,playback_busy,system_synth,ffmpeg=None,basic_providers=None):
        self.root=Path(root);self.worker=worker;self.palette=palette
        self.playback_busy=playback_busy;self.system_synth=system_synth
        self.basic_providers=basic_providers if basic_providers is not None else {}
        self._ffmpeg=ffmpeg;self._ffmpeg_checked=ffmpeg is not None
        self.lock=threading.RLock();self.jobs={};self.loaded=False;self.unavailable=[]
        self.active=None;self.cancelled=threading.Event();self.stopped=threading.Event();self.thread=None
        self.current_piece=None;self.encoder=None;self.downloads={}

    def _ensure_root(self):
        if not self.root.exists():
            # This directory is beneath the already-owned runtime root only.
            self.root.parent.mkdir(parents=True,exist_ok=True);self.root.mkdir(exist_ok=True)
        if not safe_dir(self.root) or not safe_dir(self.root.parent):raise ValueError("unsafe studio directory")
    def _dir(self,id):
        if not isinstance(id,str) or not ID.fullmatch(id):raise StudioError("无效任务编号")
        p=self.root/id
        if p.parent.resolve()!=self.root.resolve() or not safe_dir(p):raise ValueError("unsafe studio job directory")
        return p
    def _save(self,j):
        j["updatedAt"]=NOW()
        data=json.dumps(j,ensure_ascii=False,separators=(",",":"),allow_nan=False).encode("utf8")
        if len(data)>MAX_JOB_BYTES:
            raise StudioError("任务记录过大，未覆盖原记录","metadata_limit",409)
        atomic_bytes(self._dir(j["id"])/"job.json",data)
    def _load(self):
        with self.lock:
            if self.loaded:return
            self.unavailable = []
            if not self.root.exists():return
            if not safe_dir(self.root) or not safe_dir(self.root.parent):raise ValueError("unsafe studio directory")
            for p in sorted(self.root.iterdir()):
                if re.fullmatch(r"[.]deleting-[a-f0-9]{32}",p.name):
                    if not self._purge(p):self.unavailable.append(p.name)
                    continue
                if not ID.fullmatch(p.name) or p.name in self.jobs:continue
                try:
                    if not safe_dir(p):raise ValueError()
                    f=p/"job.json"
                    if regular(f).st_size>MAX_JOB_BYTES:raise ValueError()
                    j=json.loads(f.read_text(encoding="utf8"))
                    if not self._valid_job(j,p.name):raise ValueError()
                    if j["status"] in ACTIVE:
                        j.update(status="cancelled",error="服务曾退出；可恢复已验证片段",waitingReason=None)
                        self._save(j)
                    self.jobs[j["id"]]=j
                except (OSError,ValueError,KeyError,TypeError,AttributeError,RecursionError,StudioError):
                    self.unavailable.append(p.name)
            # Retry only missing records. Never reclassify a live job as cancelled.
            self.loaded=not self.unavailable

    def _valid_job(self,j,id):
        try:
            if j["schema"]!=1 or j["id"]!=id or j["status"] not in STATUSES:return False
            text=j["text"];options=j["options"];chunks=j["chunks"]
            if not isinstance(text,str) or not 1<=len(text)<=MAX_TEXT or not isinstance(chunks,list) or len(chunks)>MAX_TEXT or "".join(chunks)!=text:return False
            engine=options.get("engine")
            if (engine not in ("system","qwen","cosy","breeze") and not (isinstance(engine,str) and re.fullmatch(r"basic:[a-z0-9][a-z0-9_-]{0,47}",engine))) or not isinstance(options.get("voice"),str) or options.get("format") not in ("wav","mp3"):return False
            if any(type(options.get(k)) not in (int,float) or not math.isfinite(options[k]) for k in ("rate","pitch")):return False
            if not isinstance(j.get("parts"),list) or any(x is not None and not isinstance(x,dict) for x in j["parts"]):return False
            if not isinstance(j.get("result"),dict) or any(k not in ("wav","mp3") or not isinstance(v,dict) for k,v in j["result"].items()):return False
            if not all(isinstance(j.get(k),str) for k in ("createdAt","updatedAt")):return False
            if chunks!=split_text(text,self._cap(options["engine"])):return False
            if len(j["parts"])!=len(chunks):return False
            if not isinstance(j.get("backendRecipe"),str) or j["recipeSha"]!=self._recipe_sha(text,options,j["backendRecipe"]):return False
            return True
        except (KeyError,ValueError,TypeError,AttributeError):return False

    @staticmethod
    def _cap(engine):return 72 if engine=="system" else 120 if engine=="qwen" else 150 if engine=="cosy" else 70
    @staticmethod
    def _basic_id(engine):
        if engine == "breeze":return "breeze"
        return engine[6:] if isinstance(engine,str) and engine.startswith("basic:") else None
    def _basic_provider(self,engine):
        return self.basic_providers.get(self._basic_id(engine))
    @staticmethod
    def _recipe_sha(text,options,backend):
        return sha_bytes(json.dumps(dict(text=text,options=options,backend=backend),sort_keys=True,ensure_ascii=False,separators=(",",":"),allow_nan=False).encode("utf8"))
    def _formats(self):
        if not self._ffmpeg_checked:
            self._ffmpeg=get_ffmpeg();self._ffmpeg_checked=True
        return ["wav"]+(["mp3"] if self._ffmpeg else [])
    def capabilities(self):
        models=set(getattr(self.worker,"models",()))
        system=[]
        for id,label,gender in (("auto","系统自动","unknown"),("xiaoxiao","晓晓","female"),("nanami","七海（日语）","female")):
            if id in models:system.append(dict(id=id,label=label,gender=gender))
        if getattr(self.worker,"three_voice",False):
            system.extend((dict(id="three_male",label="云希",gender="male"),dict(id="three_female",label="慧慧",gender="female")))
        engines=[]
        if system:engines.append(dict(id="system",label="Windows 本机系统语音",voices=system))
        for en,label in (("qwen","Qwen TTS"),("cosy","CosyVoice")):
            rows=getattr(self.palette,"profiles",{}).get(en,{}).get("voices",())
            voices=[dict(id=v["id"],label=v["label"],gender=v["gender"]) for v in rows if v.get("synthesisReady",True)]
            if voices and callable(getattr(self.palette,"studio_piece",None)):engines.append(dict(id=en,label=label,voices=voices))
        for p in self.basic_providers.values():
            if p.available and callable(getattr(p.engine,"studio_recipe",None)) and callable(getattr(p.engine,"synthesize_studio",None)):
                en="breeze" if p.id=="breeze" else "basic:"+p.id
                engines.append(dict(id=en,label=p.title,voices=[dict(id=p.id,label=p.title,gender="female" if p.id=="breeze" else "unknown")]))
        return dict(engines=engines,rate=dict(min=.5,max=2.5),pitch=dict(min=.5,max=2),formats=self._formats(),limits=dict(maxChars=MAX_TEXT,maxJobs=MAX_JOBS,maxStorageBytes=MAX_STORAGE))

    def _validate_options(self,b):
        text=b.get("text");engine=b.get("engine");voice=b.get("voice");fmt=b.get("format","wav")
        if not isinstance(text,str) or not 1<=len(text)<=MAX_TEXT or not any(c.isalnum() for c in text) or any(ord(c)<32 and c not in "\r\n\t" for c in text):raise StudioError("请输入有效文字（最多20000字）")
        if not all(isinstance(x,str) for x in (engine,voice,fmt)):raise StudioError("无效引擎、音色或格式")
        caps=self.capabilities()
        selected=next((x for x in caps["engines"] if x["id"]==engine),None)
        if selected is None or voice not in {v["id"] for v in selected["voices"]}:raise StudioError("所选引擎或音色尚未就绪","voice_unavailable",503)
        if fmt not in caps["formats"]:raise StudioError("本机不支持所选输出格式","format_unavailable",503)
        rate,pitch=b.get("rate",1),b.get("pitch",1)
        if any(type(x) not in (float,int) or not math.isfinite(x) for x in (rate,pitch)) or not .5<=rate<=2.5 or not .5<=pitch<=2:raise StudioError("语速或音调超出范围")
        return text,dict(engine=engine,voice=voice,rate=float(rate),pitch=float(pitch),format=fmt)

    def _backend_recipe(self,options):
        en,voice=options["engine"],options["voice"]
        try:
            if self._basic_id(en) is not None:
                p=self._basic_provider(en)
                if p is None or not p.available or voice!=p.id:raise ValueError("basic voice unavailable")
                return p.engine.studio_recipe()
            if en!="system" and getattr(self.palette,"studio_recipe",None):return self.palette.studio_recipe(en,voice)
            if en=="system" and getattr(self.worker,"studio_recipe",None):return self.worker.studio_recipe(voice)
            # Only diagnostic stand-in workers use this simple fallback.
            return sha_bytes((en+"|"+voice).encode("utf8"))
        except (AttributeError,RuntimeError,ValueError,KeyError,OSError):raise StudioError("所选声线运行配方不可验证","voice_unavailable",503)
    def _check_backend(self,j):
        if self._backend_recipe(j["options"])!=j["backendRecipe"]:
            raise StudioError("声线或模型版本已变化，拒绝混合旧片段，请新建任务","recipe_changed",409)

    def _get(self,id):
        self._load()
        if not isinstance(id,str) or not ID.fullmatch(id) or id not in self.jobs:raise StudioError("任务不存在","not_found",404)
        return self.jobs[id]
    def _summary(self,j,detail=False):
        o=j["options"];total=len(j["chunks"]);done=sum(x is not None for x in j["parts"]);result=j.get("result") or {}
        formats=[x for x in ("wav","mp3") if x in result]
        row=dict(id=j["id"],createdAt=j["createdAt"],updatedAt=j["updatedAt"],status=j["status"],**o,chars=len(j["text"]),
                 title=" ".join(j["text"].split())[:36],totalChunks=total,completedChunks=done,
                 progressPercent=100.0 if j["status"]=="completed" else min(99.9,round(100*done/max(1,total),1)),error=j.get("error"),
                 waitingReason=j.get("waitingReason"),audioAvailable="wav" in formats,mp3Available="mp3" in formats,outputFormats=formats,durationSeconds=result.get("wav",{}).get("durationSeconds"))
        if detail:row["text"]=j["text"]
        return row
    def listing(self):
        self._load()
        with self.lock:
            result=dict(jobs=[self._summary(j) for j in sorted(self.jobs.values(),key=lambda x:x["createdAt"],reverse=True)])
            if self.unavailable:
                result["unavailable"] = self.unavailable[:MAX_JOBS]
            return result
    def detail(self,id):
        with self.lock:return dict(job=self._summary(self._get(id),True))
    def status(self,id):
        with self.lock:return dict(job=self._summary(self._get(id)))

    def _storage(self,extra=0):
        self._ensure_root();used=0
        for p in self.root.iterdir():
            if (ID.fullmatch(p.name) or re.fullmatch(r"[.]deleting-[a-f0-9]{32}",p.name)) and safe_dir(p):
                for f in p.iterdir():
                    if f.is_file():used+=regular(f).st_size
        if used+extra>MAX_STORAGE or shutil.disk_usage(self.root).free<extra+64*1024*1024:raise StudioError("本机语音历史空间不足，请删除不需要的历史","storage_full",409)
    def create(self,b):
        text,options=self._validate_options(b)
        self._load()
        with self.lock:
            if self.stopped.is_set() or self.active:raise StudioError("已有任务运行，请先结束或取消","busy",409)
            if len(self.jobs)>=MAX_JOBS:raise StudioError("历史数量已满，请先删除旧任务","history_full",409)
            self._storage(256000)
            backend=self._backend_recipe(options)
            id=secrets.token_hex(16);p=self.root/id;p.mkdir()
            chunks=split_text(text,self._cap(options["engine"]));now=NOW()
            j=dict(schema=1,id=id,text=text,options=options,chunks=chunks,parts=[None]*len(chunks),backendRecipe=backend,recipeSha=self._recipe_sha(text,options,backend),
                   status="queued",createdAt=now,updatedAt=now,error=None,waitingReason=None,result={})
            try:self._save(j)
            except Exception:
                self.loaded=False
                try:p.rmdir()
                except OSError:pass
                raise
            self.jobs[id]=j;self._start(j)
            return dict(job=self._summary(j))
    def _start(self,j):
        self.cancelled.clear();self.active=j["id"];self.thread=threading.Thread(target=self._run,args=(j,),daemon=True,name="text-studio-job");self.thread.start()
    def _set(self,j,status,reason=None,error=None):
        with self.lock:j.update(status=status,waitingReason=reason,error=error);self._save(j)
    def cancel(self,id):
        with self.lock:
            j=self._get(id)
            if self.active==id:
                self.cancelled.set();self._cancel_piece();return dict(job=self._summary(j)|{"cancelRequested":True})
            if j["status"] in ACTIVE:self._set(j,"cancelled")
            return dict(job=self._summary(j))
    def _cancel_piece(self):
        try:
            if getattr(self.worker,"preempt_studio",None):self.worker.preempt_studio()
        except (RuntimeError,OSError):pass
        piece=self.current_piece
        if piece is not None:
            try:self.palette.cancel_studio_piece(*piece)
            except (AttributeError,RuntimeError,ValueError):pass
        p=self.encoder
        if p is not None and p.poll() is None:
            try:p.terminate()
            except OSError:pass
    def _aborted(self):return self.stopped.is_set() or self.cancelled.is_set()
    def resume(self,id):
        self._load()
        with self.lock:
            j=self._get(id)
            if self.stopped.is_set() or self.active:raise StudioError("已有任务运行","busy",409)
            if j["status"] not in ("failed","cancelled"):raise StudioError("任务无需恢复","invalid_state",409)
            self._validate_options(dict(text=j["text"],**j["options"]))
            self._check_backend(j)
            self._verify_parts(j)
            self._verify_result(j)
            self._set(j,"queued");self._start(j);return dict(job=self._summary(j))

    def _verify_parts(self,j):
        for i,receipt in enumerate(j["parts"]):
            if receipt is None:continue
            expected=sha_bytes(j["chunks"][i].encode("utf8"))
            if receipt.get("textSha")!=expected or receipt.get("recipeSha")!=j["recipeSha"]:raise StudioError("已存片段与原文字不一致","corrupt",409)
            if receipt.get("silent") is True:
                if any(c.isalnum() for c in j["chunks"][i]):raise StudioError("已存片段错误","corrupt",409)
                continue
            p=self._dir(j["id"])/("part-%05d.wav"%i)
            try:
                if regular(p).st_size!=receipt["bytes"]:raise ValueError()
                with p.open("rb") as f:
                    if file_digest(f)!=receipt["sha256"]:raise ValueError()
                    with wave.open(f,"rb") as w:
                        if (w.getframerate(),w.getnchannels(),w.getsampwidth(),w.getnframes())!=(24000,1,2,receipt["frames"]):raise ValueError()
            except (OSError,ValueError,KeyError,TypeError,wave.Error):raise StudioError("已存音频核验失败，无法安全恢复","corrupt",409)
    def _verify_result(self,j):
        for fmt,r in j.get("result",{}).items():
            try:
                if fmt not in ("wav","mp3"):raise ValueError()
                p=self._dir(j["id"])/("result."+fmt)
                if regular(p).st_size!=r["bytes"]:raise ValueError()
                with p.open("rb") as f:
                    if file_digest(f)!=r["sha256"]:raise ValueError()
            except (OSError,ValueError,KeyError,TypeError):raise StudioError("保存的完整音频核验失败","corrupt",409)

    def _wait_playback(self,j):
        while not self._aborted() and self.playback_busy():
            if j["status"]!="waiting" or j.get("waitingReason")!="reader_busy":self._set(j,"waiting","reader_busy")
            self.cancelled.wait(.35)
        if self._aborted():raise InterruptedError()
    def _piece(self,j,t):
        o=j["options"];self._wait_playback(j)
        selected=self._basic_id(o["engine"])
        for provider in self.basic_providers.values():
            if provider.id!=selected:provider.engine.release_idle()
        if o["engine"]=="system":
            while not self._aborted():
                self._wait_playback(j)
                if j["status"]!="running":self._set(j,"running")
                try:return self.system_synth(t,o["rate"],o["pitch"],o["voice"])
                except StudioRetry:
                    if self._aborted():raise InterruptedError()
                    self._set(j,"waiting","reader_busy");self.cancelled.wait(.3)
            raise InterruptedError()
        if self._basic_id(o["engine"]) is not None:
            from breeze_basic import BreezeFailure
            p=self._basic_provider(o["engine"])
            if p is None or not p.available or o["voice"]!=p.id:raise StudioError("所选电脑音色尚未就绪","voice_unavailable",503)
            deadline=time.monotonic()+360
            while not self._aborted():
                self._wait_playback(j)
                if j["status"]!="running":self._set(j,"running")
                try:return p.engine.synthesize_studio(t,o["rate"],o["pitch"],self.playback_busy)
                except BreezeFailure as e:
                    if self._aborted():raise InterruptedError() from e
                    if e.code not in ("breeze_busy","gpu_busy","ram_low_start","ram_low_runtime","lease_busy"):
                        raise StudioError("所选电脑音色合成失败",e.code,503) from e
                    if time.monotonic()>deadline:raise StudioError("等待电脑语音模型资源超时","resource_timeout",503)
                    self._set(j,"waiting","reader_busy" if self.playback_busy() else e.code);self.cancelled.wait(.3)
            raise InterruptedError()
        args=(o["engine"],t,o["rate"],o["pitch"],o["voice"]);self.current_piece=args
        deadline=time.monotonic()+360;made=False
        try:
            while not self._aborted():
                self._wait_playback(j)
                raw,state,retry=self.palette.studio_piece(*args)
                if raw is not None:
                    made=True;return raw
                if state=="unavailable":raise StudioError("所选神经音色不可用，未使用其它引擎","voice_unavailable",503)
                reason="reader_busy" if state=="reader_busy" else "resource_busy" if state=="deferred" else "neural_queue"
                # Read the existing numerical reason, never hidden source text.
                if state=="deferred":
                    try:reason=self.palette.snapshot()["engines"][o["engine"]].get("lastReason") or reason
                    except (AttributeError,KeyError,TypeError):pass
                wanted="running" if state=="running" else "waiting"
                if j["status"]!=wanted or j.get("waitingReason")!=(None if wanted=="running" else reason):
                    self._set(j,wanted,None if wanted=="running" else reason)
                if time.monotonic()>deadline:raise StudioError("等待模型资源超时，可稍后恢复","resource_timeout",503)
                self.cancelled.wait(min(1.0,max(.15,retry/1000)))
            raise InterruptedError()
        finally:
            if not made:
                try:self.palette.cancel_studio_piece(*args)
                except (AttributeError,RuntimeError,ValueError):pass
            self.current_piece=None

    def _run(self,j):
        try:
            self._check_backend(j);self._verify_parts(j);self._verify_result(j)
            for i,t in enumerate(j["chunks"]):
                if self._aborted():raise InterruptedError()
                if j["parts"][i] is not None:continue
                self._check_backend(j)
                receipt=dict(textSha=sha_bytes(t.encode("utf8")),recipeSha=j["recipeSha"])
                if not any(c.isalnum() for c in t):receipt["silent"]=True
                else:
                    raw=self._piece(j,t)
                    if self._aborted():raise InterruptedError()
                    wav,frames=normalize_wave(raw);self._storage(len(wav))
                    atomic_bytes(self._dir(j["id"])/("part-%05d.wav"%i),wav)
                    receipt.update(bytes=len(wav),sha256=sha_bytes(wav),frames=frames)
                with self.lock:j["parts"][i]=receipt;self._save(j)
            if self._aborted():raise InterruptedError()
            self._set(j,"running")
            if "wav" not in j["result"]:self._combine(j)
            if j["options"]["format"]=="mp3" and "mp3" not in j["result"]:self._mp3(j)
            if self._aborted():raise InterruptedError()
            self._set(j,"completed")
        except InterruptedError:self._set(j,"cancelled",error="已停止，可恢复未完成片段")
        except StudioError as e:self._set(j,"failed",error=str(e))
        except (OSError,ValueError,RuntimeError,TypeError,MemoryError,wave.Error,subprocess.SubprocessError):
            self._set(j,"failed",error="合成或本地保存未完成，可恢复已验证片段")
        finally:
            self._cancel_piece()
            with self.lock:self.active=None;self.current_piece=None;self.encoder=None

    def _combine(self,j):
        self._verify_parts(j);total=sum(x.get("frames",0) for x in j["parts"])
        if not total:raise ValueError("empty studio audio")
        self._storage(total*2+44);p=self._dir(j["id"])
        tmp=p/(".write-"+secrets.token_hex(12)+".tmp")
        try:
            with wave.open(str(tmp),"wb") as out:
                out.setparams((1,2,24000,total,"NONE","not compressed"))
                for i,r in enumerate(j["parts"]):
                    if self._aborted():raise InterruptedError()
                    if r.get("silent"):continue
                    with wave.open(str(p/("part-%05d.wav"%i)),"rb") as w:
                        while w.tell()<w.getnframes():
                            if self._aborted():raise InterruptedError()
                            out.writeframesraw(w.readframes(32768))
            with tmp.open("rb+") as f:
                f.flush();os.fsync(f.fileno());digest=file_digest(f)
                with wave.open(f,"rb") as w:
                    if w.getnframes()!=total or w.getframerate()!=24000:raise ValueError("bad final WAV")
            os.replace(tmp,p/"result.wav")
            with self.lock:
                j["result"]["wav"]=dict(file="result.wav",bytes=regular(p/"result.wav").st_size,sha256=digest,durationSeconds=round(total/24000,5));self._save(j)
        finally:
            try:tmp.unlink()
            except FileNotFoundError:pass

    def _mp3(self,j):
        if not self._ffmpeg:raise StudioError("本机 FFmpeg 不可用，已保留 WAV","format_unavailable",503)
        self._verify_result(j);p=self._dir(j["id"])
        tmp=p/(".write-"+secrets.token_hex(12)+".tmp")
        # Match libmp3lame's 96 kbps output, with frame rounding and header reserve.
        with wave.open(str(p/"result.wav"),"rb") as wav:
            expected=wav.getnframes()/wav.getframerate()
        estimate=math.ceil(expected * 12000) + 256 * 1024
        self._storage(estimate)
        try:
            self._wait_playback(j)
            args=[self._ffmpeg,"-nostdin","-hide_banner","-loglevel","error","-y","-i",str(p/"result.wav"),"-threads","1","-codec:a","libmp3lame","-b:a","96k","-f","mp3",str(tmp)]
            proc=subprocess.Popen(args,cwd=p,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,creationflags=getattr(subprocess,"CREATE_NO_WINDOW",0));self.encoder=proc
            deadline=time.monotonic()+min(600,max(30,expected*2))
            try:
                while proc.poll() is None:
                    if self._aborted():raise InterruptedError()
                    if self.playback_busy():raise StudioError("原听书优先，已保留WAV，可恢复MP3导出","reader_busy",409)
                    if shutil.disk_usage(p).free < 64*1024*1024 or (tmp.exists() and regular(tmp).st_size>estimate):
                        raise StudioError("导出空间不足，已保留 WAV","storage_full",409)
                    if time.monotonic()>deadline:raise TimeoutError("MP3 timeout")
                    self.cancelled.wait(.2)
                if proc.returncode!=0 or regular(tmp).st_size<128:raise ValueError("MP3 failed")
            finally:
                if proc.poll() is None:
                    proc.terminate()
                    try:proc.wait(timeout=3)
                    except subprocess.TimeoutExpired:proc.kill();proc.wait(timeout=3)
                self.encoder=None
            with tmp.open("rb+") as f:
                header=f.read(3)
                if not (header.startswith(b"ID3") or len(header)>=2 and header[0]==255 and header[1]&224==224):raise ValueError("invalid MP3 header")
                f.flush();os.fsync(f.fileno());digest=file_digest(f)
            self._storage(0);os.replace(tmp,p/"result.mp3")
            with self.lock:
                j["result"]["mp3"]=dict(file="result.mp3",bytes=regular(p/"result.mp3").st_size,sha256=digest,durationSeconds=expected);self._save(j)
        finally:
            try:tmp.unlink()
            except FileNotFoundError:pass

    class _Download:
        def __init__(self,owner,id,f):self.owner=owner;self.id=id;self.f=f
        def __enter__(self):return self
        def read(self,n):return self.f.read(n)
        def __exit__(self,*_):
            try:self.f.close()
            finally:
                with self.owner.lock:
                    left=self.owner.downloads[self.id]-1
                    if left:self.owner.downloads[self.id]=left
                    else:self.owner.downloads.pop(self.id,None)

    def audio_file(self,id,fmt):
        if fmt not in ("wav","mp3"):raise StudioError("无效格式")
        with self.lock:
            j=self._get(id);r=j.get("result",{}).get(fmt)
            if not r:raise StudioError("音频尚未完成","not_ready",409)
            p=self._dir(id)/("result."+fmt)
            try:
                if regular(p).st_size!=r["bytes"]:raise ValueError()
                f=p.open("rb")
                if file_digest(f)!=r["sha256"]:f.close();raise ValueError()
                self.downloads[id]=self.downloads.get(id,0)+1
                return self._Download(self,id,f),r["bytes"],"audio/wav" if fmt=="wav" else "audio/mpeg"
            except (OSError,ValueError,KeyError,TypeError):raise StudioError("保存的音频核验失败","corrupt",409)

    @staticmethod
    def _owned_files(p):
        if not safe_dir(p):raise ValueError("unsafe studio directory")
        files=list(p.iterdir())
        for f in files:
            if f.name not in ("job.json","result.wav","result.mp3") and not CHUNK_NAME.fullmatch(f.name) and not re.fullmatch(r"[.]write-[a-f0-9]{24}[.]tmp",f.name):
                raise StudioError("目录含非工作室文件，拒绝删除","unsafe",409)
            regular(f)
        return files

    def _purge(self,p):
        try:
            for f in self._owned_files(p):f.unlink()
            p.rmdir()
            return True
        except (OSError,ValueError,StudioError):
            return False

    def delete(self,id):
        with self.lock:
            self._get(id)
            if self.active==id or self.downloads.get(id,0):raise StudioError("任务正在运行或下载，请稍候","busy",409)
            p=self._dir(id)
            self._owned_files(p)
            trash=self.root/(".deleting-"+id)
            # A failed rename leaves the whole job usable. After rename the job
            # is logically gone; interrupted cleanup can finish on the next load.
            p.rename(trash)
            self.jobs.pop(id,None)
            if not self._purge(trash):
                self.loaded=False
                return dict(deleted=True,cleanupPending=True)
            return dict(deleted=True)

    def close(self):
        self.stopped.set();self.cancelled.set()
        with self.lock:
            self._cancel_piece()
            if self.active in self.jobs:
                j=self.jobs[self.active]
                try:self._set(j,"cancelled",error="服务已退出，可恢复未完成片段")
                except OSError:pass
        t=self.thread
        if t and t.is_alive():t.join(timeout=8)
