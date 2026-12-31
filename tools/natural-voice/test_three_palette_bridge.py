import http.client
import json
import threading
import unittest
import io
import wave
from unittest.mock import patch
from bridge import BridgeServer
from test_three_voice import wav

TEXT='她问：“桥修好了吗？”他答道：“可以通车了。”'
class Palette:
    narrators=('system','qwen','cosy');casts=('system','qwen','cosy','mixed')
    def __init__(self):self.calls=[];self.lookups=[];self.ready=set();self.closed=False
    def try_piece(self,role,preset,text,rate,pitch):
        self.calls.append((role,preset,text,rate,pitch))
        return wav(2400,24000) if role in self.ready else None
    def lookup_piece(self,role,preset,text,rate,pitch):
        self.lookups.append((role,preset,text,rate,pitch))
        return wav(2400,24000) if role in self.ready else None
    def piece_status(self,role,preset,text,rate,pitch,enqueue=False):
        return ("ready",0) if role in self.ready else ("queued",700)
    def close(self):self.closed=True
class System:
    three_voice=True; models=['auto']; languages=['zh-CN']
    def __init__(self):self.calls=[]
    def synthesize(self,t,r,p,l,m):self.calls.append((t,m));return wav(2205,22050)
class WireTests(unittest.TestCase):
    def setUp(self):
        self.p=Palette();self.w=System()
        self.s=BridgeServer(('127.0.0.1',0),{'id':'c'*32,'key':'0123456789ABCDEF'},self.w,palette=self.p)
        self.t=threading.Thread(target=self.s.serve_forever,daemon=True);self.t.start()
        self.patch=patch("three_voice.EVIDENCE.infer",return_value=());self.patch.start()
    def tearDown(self):
        self.patch.stop();self.s.shutdown();self.s.server_close();self.t.join(2);self.assertTrue(self.p.closed)
    def post(self,path,jsonbody=None,key='0123456789ABCDEF'):
        c=http.client.HTTPConnection('127.0.0.1',self.s.server_port,timeout=3)
        try:
            c.request("POST" if jsonbody is not None else "GET",path,
                      json.dumps(jsonbody).encode() if jsonbody is not None else None,
                      headers={'Authorization':'Bearer '+key})
            r=c.getresponse();self.headers=dict(r.getheaders());return r.status,r.read()
        finally:c.close()
    def body(self):return {'text':TEXT,'language':'zh-CN','threeVoice':True,'threeNarrator':'system','threeCast':'mixed'}
    def test_health_and_prewarm_do_not_speak(self):
        self.assertIn('mixed',json.loads(self.post('/v1/health')[1])['threeVoiceCasts'])
        self.assertEqual(self.post('/v1/prepare-three',self.body(),'bad')[0],403)
        status,b=self.post('/v1/prepare-three',self.body());self.assertEqual(status,202)
        self.assertFalse(json.loads(b)['ready']);self.assertFalse(self.w.calls)
        self.assertEqual([(r,p) for r,p,*_ in self.p.calls],[('female','cosy'),('male','qwen')])
    def test_miss_falls_back_exactly_once(self):
        self.p.ready={'female'}
        st,b=self.post('/v1/speak',self.body())
        self.assertEqual(st,200);self.assertEqual(self.w.calls,[(TEXT,'auto')])
    def test_complete_mix_and_neural_narrator_without_quotes(self):
        self.p.ready={'female','male','narrator'}
        st,b=self.post('/v1/speak',self.body());self.assertEqual(st,200)
        with wave.open(io.BytesIO(b)) as f:self.assertEqual(f.getnframes(),8820)
        self.assertEqual(self.w.calls,[('她问：','auto'),('他答道：','auto')]);self.w.calls.clear()
        q=self.body()|{'threeNarrator':'qwen','text':'今天的天色很好。'}
        st,b=self.post('/v1/speak',q);self.assertEqual(st,200);self.assertFalse(self.w.calls)
        self.assertEqual(self.p.calls[-1][:3],('narrator','qwen',q['text']))
    def test_explicit_model_checkboxes_and_exclusions(self):
        self.p.ready={'narrator','male','female'}
        base={'text':TEXT,'language':'zh-CN','threeVoice':True}
        for engines,narrator,cast in [((),None,None),(('qwen',),'qwen','qwen'),(('cosy',),'cosy','cosy'),(('qwen','cosy'),'cosy','qwen')]:
            with self.subTest(engines=engines):
                self.p.calls.clear();self.w.calls.clear()
                st,b=self.post('/v1/speak',base|{'threeEngines':list(engines)})
                self.assertEqual(st,200)
                if engines:
                    self.assertEqual([p for _,p,*rest in self.p.calls],[narrator,cast,narrator,cast])
                    self.assertFalse(self.w.calls)
                else:
                    self.assertFalse(self.p.calls);self.assertEqual(self.w.calls,[(TEXT,'auto')])
        self.p.calls.clear()
        for bad in [{'threeEngines':['qwen'],'threeCast':'cosy'},
                    {'threeEngines':['cosy'],'threeNarrator':'qwen'},
                    {'threeEngines':['qwen'],'threeCast':'mixed'},
                    {'threeEngines':['qwen','qwen']},{'threeEngines':['unknown']}]:
            for route in ['/v1/prepare-three','/v1/speak']:
                self.assertEqual(self.post(route,base|bad)[0],400)
        self.assertFalse(self.p.calls)
    def test_new_readiness_and_ready_only(self):
        h=json.loads(self.post('/v1/health')[1])
        self.assertTrue(h['threeVoiceStatus'])
        body=self.body()
        st,b=self.post('/v1/prepare-three',body)
        self.assertEqual(json.loads(b),dict(ready=False,eligible=True,status='queued',retryAfterMs=700))
        self.p.calls.clear()
        st,b=self.post('/v1/speak',body|{'threeReadyOnly':True})
        self.assertEqual(self.headers['X-InkReader-Voice-Mode'],'fallback')
        self.assertEqual(self.headers['X-InkReader-Voice-Status'],'queued')
        self.assertEqual(self.w.calls,[(TEXT,'auto')]);self.w.calls.clear()
        self.assertEqual(self.p.calls,[]);self.assertEqual(len(self.p.lookups),2)
        self.p.ready={'female','male'}
        st,b=self.post('/v1/prepare-three',body)
        self.assertEqual(json.loads(b),dict(ready=True,eligible=True,status='ready',retryAfterMs=0))
        self.p.calls.clear()
        st,b=self.post('/v1/speak',body|{'threeReadyOnly':True})
        self.assertEqual(self.headers['X-InkReader-Voice-Mode'],'neural')
        self.assertEqual(self.headers['X-InkReader-Voice-Status'],'ready')
        self.assertFalse(self.p.calls)
        self.assertEqual(self.post('/v1/speak',body|{'threeReadyOnly':'yes'})[0],400)
        status,b=self.post('/v1/prepare-three',body|{'threeVoice':False})
        self.assertEqual(json.loads(b),dict(ready=False,eligible=False,status='ineligible',retryAfterMs=0))
    def test_long_neural_piece_caps_preserve_roles_and_text(self):
        from three_voice import split_neural_parts,plan
        pieces=[('narrator','山路渐渐变得平坦，'*30),('male','“'+'远山一片苍茫。'*22+'”'),('female','“'+'风很轻，'*44+'”')]
        result=split_neural_parts(pieces,'cosy','mixed')
        self.assertEqual(''.join(t for _,t in pieces),''.join(t for _,t in result))
        for role,_ in pieces:
            self.assertEqual(''.join(t for r,t in pieces if r==role),''.join(t for r,t in result if r==role))
        for role,t in result:
            self.assertLessEqual(len(t),125 if role=='male' else 160)
        self.assertTrue(all(t[-1] in "。！？；!?;\n，、：,:" for role,t in result if len(t)>=80 and t[-1] not in ('平','坦','”')))
        short=[('male','“短句。”')]
        self.assertEqual(split_neural_parts(short,'qwen','qwen'),short)
        self.p.ready={'narrator','male','female'}
        text='她说：“'+'山花烂漫，'*39+'”他道：“'+'清泉石上流。'*30+'”'
        request=dict(text=text,language='zh-CN',threeVoice=True,threeEngines=['qwen'])
        st,b=self.post('/v1/prepare-three',request);self.assertTrue(json.loads(b)['ready'])
        sent=[(r,t) for r,p,t,*_ in self.p.calls];self.assertEqual(''.join(t for _,t in sent),text)
        self.assertTrue(all(len(t)<=125 for _,t in sent));self.p.calls.clear()
        st,b=self.post('/v1/speak',request|{'threeReadyOnly':True});self.assertEqual(st,200)
        self.assertEqual(self.headers['X-InkReader-Voice-Mode'],'neural');self.assertFalse(self.p.calls)
        self.assertEqual(self.post('/v1/prepare-three',request|{'text':'她说：“短句。”他答：“好的。”'*20})[0],202)
        status,b=self.post('/v1/prepare-three',request|{'text':'她说：“短句。”他答：“好的。”'*20})
        self.assertEqual(json.loads(b)['status'],'ineligible')
    def test_unsupported_does_not_enqueue(self):
        self.assertEqual(self.post('/v1/speak',self.body()|{'threeCast':'other'})[0],400)
        self.p.casts=('system',)
        st,b=self.post('/v1/speak',self.body());self.assertEqual(st,200)
        self.assertFalse(self.p.calls);self.assertEqual(self.w.calls,[(TEXT,'auto')])
if __name__=='__main__':unittest.main()
