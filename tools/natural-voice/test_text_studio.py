"""Isolated local studio API tests. Diagnostic PCM only, no model or OS TTS."""
from pathlib import Path
import array,http.client,io,json,secrets,tempfile,threading,time,unittest,wave
from bridge import BridgeServer
from experimental_neural import NeuralPalette
from text_studio import TextStudio,split_text

def pcm():
    b=io.BytesIO()
    with wave.open(b,"wb") as w:
        w.setparams((1,2,24000,0,"NONE","not compressed"));w.writeframes(array.array("h",[1000,-1000]*1200).tobytes())
    return b.getvalue()
class FakeWorker:
    models=["auto","xiaoxiao","nanami"];three_voice=True;languages=["zh-CN"]
    def __init__(self):self.calls=[];self.block_on=None;self.entered=threading.Event();self.release=threading.Event()
    def synthesize(self,text,rate,pitch,lang,voice):
        self.calls.append((text,voice,rate,pitch))
        if self.block_on==len(self.calls):self.entered.set();self.release.wait(3)
        return pcm()
class FakePalette:
    narrators=["system","qwen"];casts=["system","qwen"]
    profiles={"qwen":{"voices":[dict(id="Serena",label="Serena",gender="female"),dict(id="hidden",label="Not ready",gender="male",synthesisReady=False)]},"cosy":{"voices":[dict(id="local-synthetic-test",label="Test",gender="male",synthesisReady=True)]}}
    def __init__(self):self.calls=[];self.fail=False;self.preemptions=0;self.recipe="fixture-model-v1"
    def studio_recipe(self,*_):return self.recipe
    def studio_piece(self,*a):
        self.calls.append(a)
        return (None,"unavailable",0) if self.fail else (pcm(),"ready",0)
    def cancel_studio_piece(self,*_):pass
    def preempt_studio(self):self.preemptions+=1
    def close(self):pass

class StudioWire(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(prefix="ink-studio-test-")
        self.root=Path(self.tmp.name)/"text-studio";self.worker=FakeWorker();self.palette=FakePalette()
        self.s=BridgeServer(("127.0.0.1",0),{"id":secrets.token_hex(16),"key":secrets.token_hex(8)},self.worker,palette=self.palette,studio_root=self.root)
        self.s.studio._ffmpeg_checked=True;self.s.studio._ffmpeg=None
        self.s.lifecycle.grace=120
        self.sid=secrets.token_hex(16);self.s.lifecycle.pulse(self.sid)
        self.t=threading.Thread(target=self.s.serve_forever,daemon=True);self.t.start()
    def tearDown(self):
        self.worker.release.set();self.s.shutdown();self.s.server_close();self.t.join(2);self.tmp.cleanup()
    def req(self,path,b=None,auth=True,host=None):
        c=http.client.HTTPConnection("127.0.0.1",self.s.server_port,timeout=5)
        headers={"X-InkReader-Console":self.s.console_token,"X-InkReader-Session":self.sid} if auth else {}
        if host:headers["Host"]=host
        try:
            c.request("GET" if b is None else "POST",path,None if b is None else json.dumps(b,ensure_ascii=False).encode("utf8"),headers)
            r=c.getresponse();return r.status,dict(r.getheaders()),r.read()
        finally:c.close()
    def api(self,op,b=None,query=""):
        st,h,raw=self.req("/local/studio/"+op+query,b);return st,json.loads(raw)
    def await_state(self,id,state):
        end=time.monotonic()+5
        while time.monotonic()<end:
            j=self.api("status",query="?id="+id)[1]["job"]
            if j["status"] in state:return j
            time.sleep(.025)
        self.fail("studio job did not reach "+str(state)+": "+j["status"])
    def test_auth_and_actual_pcm_history(self):
        self.assertEqual(self.req("/local/studio/list",auth=False)[0],403)
        self.assertEqual(self.req("/local/studio/list",host="192.168.1.3")[0],403)
        caps=self.api("capabilities")[1]
        self.assertEqual(caps["formats"],["wav"])
        self.assertNotIn("hidden",[v["id"] for x in caps["engines"] for v in x["voices"]])
        text="春风吹过山间。"*26+"\r\n最后一句。"
        st,b=self.api("create",dict(text=text,engine="system",voice="xiaoxiao",rate=1,pitch=1,format="wav"))
        self.assertEqual(st,202);id=b["job"]["id"]
        j=self.await_state(id,("completed","failed"));self.assertEqual(j["status"],"completed",j)
        self.assertEqual(j["progressPercent"],100)
        self.assertEqual("".join(x[0] for x in self.worker.calls),text)
        self.assertEqual(self.api("detail",query="?id="+id)[1]["job"]["text"],text)
        st,h,audio=self.req("/local/studio/audio?id="+id+"&format=wav")
        self.assertEqual(st,200);self.assertEqual(h["Content-Type"],"audio/wav")
        with wave.open(io.BytesIO(audio),"rb") as w:self.assertEqual(w.getnframes(),len(self.worker.calls)*2400)
        # New controller reads the same verified history without auto work.
        another=TextStudio(self.root,self.worker,self.palette,lambda:False,self.worker.synthesize,ffmpeg="")
        another._ffmpeg_checked=True
        self.assertEqual(another.detail(id)["job"]["text"],text);another.close()
        self.assertEqual(self.api("delete",dict(id=id)),(200,{"deleted":True}))
        self.assertEqual(self.api("detail",query="?id="+id)[0],404)
    def test_cancel_resume_verified_chunks(self):
        text="第一句说完。"*25+"最后一句。";self.worker.block_on=2
        st,b=self.api("create",dict(text=text,engine="system",voice="xiaoxiao"));id=b["job"]["id"]
        self.assertTrue(self.worker.entered.wait(3));self.assertEqual(self.api("cancel",dict(id=id))[0],200)
        self.worker.release.set();j=self.await_state(id,("cancelled","failed"));self.assertEqual(j["status"],"cancelled")
        self.assertEqual(j["completedChunks"],1)
        started=len(self.worker.calls);self.worker.block_on=None
        self.assertEqual(self.api("resume",dict(id=id))[0],202)
        j=self.await_state(id,("completed","failed"));self.assertEqual(j["status"],"completed")
        self.assertEqual(self.worker.calls[started][0],split_text(text,72)[1])
        self.assertEqual(j["completedChunks"],j["totalChunks"])
    def test_neural_no_fallback_and_reader_preemption(self):
        self.palette.fail=True
        st,b=self.api("create",dict(text="原创诊断句。",engine="qwen",voice="Serena"));id=b["job"]["id"]
        j=self.await_state(id,("failed",));self.assertEqual(j["status"],"failed")
        self.assertEqual(self.worker.calls,[])
        self.palette.fail=False
        self.palette.recipe="fixture-model-v2"
        self.assertEqual(self.api("resume",dict(id=id))[0],409)
        self.palette.recipe="fixture-model-v1"
        self.assertEqual(self.api("resume",dict(id=id))[0],202)
        j=self.await_state(id,("completed","failed"));self.assertEqual(j["status"],"completed")
        self.assertEqual(self.worker.calls,[])
        # Reader-authenticated request triggers preemption, not studio API.
        c=http.client.HTTPConnection("127.0.0.1",self.s.server_port,timeout=3)
        try:
            c.request("POST","/v1/speak",json.dumps(dict(text="普通读书。",language="zh-CN")).encode(),{"Authorization":"Bearer "+self.s.config["key"]})
            self.assertEqual(c.getresponse().status,200)
        finally:c.close()
        self.assertGreater(self.palette.preemptions,0)
    def test_reject_invalid_options_and_paths(self):
        for b in [dict(text="abc",engine="qwen",voice="hidden"),dict(text="abc",engine="system",voice="unknown"),dict(text="abc",engine="system",voice="xiaoxiao",format="mp3"),dict(text="abc",engine="system",voice="xiaoxiao",rate=5)]:
            self.assertIn(self.api("create",b)[0],(400,503))
        self.assertEqual(self.api("detail",query="?id=../config.json")[0],404)
    def test_palette_studio_tag_never_cancels_reader(self):
        p=NeuralPalette(base=Path(self.tmp.name)/"absent");p.thread.join(2)
        p._available=("qwen",);p._profiles=self.palette.profiles;p._disk_reader=None
        a=p._key("narrator","qwen","工作室原创句。",1,1,"Serena")
        b=p._key("narrator","qwen","原朗读原创句。",1,1,"Serena")
        self.assertEqual(p.studio_piece("qwen",a[2],1,1,"Serena")[1],"queued")
        p.try_piece("narrator","qwen",b[2],1,1,voice_id="Serena")
        p.preempt_studio()
        self.assertNotIn(a,p.pending);self.assertIn(b,p.pending)
        p.pending.clear();self.assertEqual(p.studio_piece("qwen",a[2],1,1,"Serena")[1],"queued")
        p.try_piece("narrator","qwen",a[2],1,1,voice_id="Serena")
        p.preempt_studio();self.assertIn(a,p.pending) # identical reader request promoted
        p.pending.clear();p.inflight.add(a);p._studio_keys.add(a)
        p.preempt_studio();self.assertIn(a,p._studio_cancelled)
        p.try_piece("narrator","qwen",a[2],1,1,voice_id="Serena")
        self.assertNotIn(a,p._studio_cancelled);self.assertNotIn(a,p._studio_keys)
        p.close()
if __name__=="__main__":unittest.main()
