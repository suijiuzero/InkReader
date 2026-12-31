"""Actual computer audio/source reporting, no private voices or real book contents."""
import base64,http.client,json,io,queue,threading,unittest
from bridge import BridgeServer,SapiWorker,VoiceSynthesisFailure
KEY="0123456789ABCDEF"
AUDIO=b"RIFF"+bytes(4)+b"WAVE"+bytes(40)

class Worker:
    models=["auto","xiaoxiao"]
    three_voice=True
    error=None
    def synthesize(self,*args):
        if self.error:raise VoiceSynthesisFailure(self.error)
        return AUDIO
    def source_for_thread(self):return "pc_xiaoxiao"
class Palette:
    profiles_ready=True
    profiles={}
    narrators=("system",)
    casts=("system",)
    def close(self):pass
    def snapshot(self):return {}

class PlaybackReport(unittest.TestCase):
    def setUp(self):
        self.worker=Worker()
        self.s=BridgeServer(("127.0.0.1",0),{"id":"a"*32,"key":KEY},self.worker,palette=Palette())
        self.t=threading.Thread(target=self.s.serve_forever,daemon=True);self.t.start()
    def tearDown(self):self.s.shutdown();self.s.server_close();self.t.join(2)
    def req(self,path,body=None):
        c=http.client.HTTPConnection("127.0.0.1",self.s.server_port,timeout=3)
        try:
            c.request("GET" if body is None else "POST",path,None if body is None else json.dumps(body).encode(),{"Authorization":"Bearer "+KEY})
            r=c.getresponse();return r.status,dict(r.getheaders()),r.read()
        finally:c.close()
    def test_real_pc_source_even_when_neural_unavailable(self):
        p={"text":"原创测试","model":"xiaoxiao","language":"zh-CN"}
        st,h,b=self.req("/v1/speak",p);self.assertEqual(st,200);self.assertEqual(h["X-InkReader-Voice-Source"],"pc_xiaoxiao");self.assertEqual(h["X-InkReader-Voice-Mode"],"system")
        p.update(threeVoice=True,threeNarrator="cosy",threeCast="qwen")
        st,h,b=self.req("/v1/speak",p);self.assertEqual(st,200);self.assertEqual(h["X-InkReader-Voice-Source"],"pc_xiaoxiao");self.assertEqual(h["X-InkReader-Voice-Mode"],"fallback")
        self.assertEqual(self.s.dashboard_snapshot()["playback"]["lastSource"],"pc_xiaoxiao")
        self.assertEqual(self.req("/v1/speak",dict(text="测试",model="phone"))[0],400)
    def test_generic_error_counts_and_no_text(self):
        self.worker.error="sapi_busy"
        st,h,b=self.req("/v1/speak",dict(text="原创内容",model="xiaoxiao"));self.assertEqual(st,503);self.assertEqual(json.loads(b)["code"],"sapi_busy")
        snap=self.s.dashboard_snapshot()["playback"]
        self.assertEqual(snap["failureReasons"],{"sapi_busy":1});self.assertEqual(snap["lastFailure"],"sapi_busy")
        self.assertNotIn("原创内容",json.dumps(snap,ensure_ascii=False))
        self.worker.error=None
        st,_,b=self.req("/v1/speak",dict(text="另一句",model="xiaoxiao"));self.assertEqual(st,200)
    def test_health_version(self):
        st,_,b=self.req("/v1/health");self.assertEqual(st,200);self.assertEqual(json.loads(b)["playbackReportVersion"],1)

class Process:
    def __init__(self):self.stdin=io.StringIO();self.killed=False
    def poll(self):return None if not self.killed else 0
    def kill(self):self.killed=True
    def wait(self,timeout=5):return 0

class SapiErrorRecovery(unittest.TestCase):
    def test_per_utterance_failure_does_not_destroy_healthy_worker(self):
        w=SapiWorker();p=Process();w.process=p;w.lines=queue.Queue()
        w.lines.put(json.dumps({"ok":False,"error":"sapi_speak_failed","hresult":-1}))
        with self.assertRaises(VoiceSynthesisFailure) as e:w.synthesize("原创一",1,1,"zh-CN","xiaoxiao")
        self.assertEqual(e.exception.code,"sapi_speak_failed");self.assertFalse(p.killed)
        w.lines.put(json.dumps({"ok":True,"source":"pc_xiaoxiao","voice":"Xiaoxiao","audio":base64.b64encode(AUDIO).decode()}))
        self.assertEqual(w.synthesize("原创二",1,1,"zh-CN","xiaoxiao"),AUDIO)
        self.assertEqual(w.source_for_thread(),"pc_xiaoxiao");self.assertEqual(w.snapshot()["failureReasons"],{"sapi_speak_failed":1})
        self.assertEqual(w.snapshot()["lastSource"],"pc_xiaoxiao")
        w.close()

if __name__=="__main__":unittest.main()
