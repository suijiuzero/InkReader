import io, re, wave, unittest
from unittest.mock import patch
import three_voice as tv
from speech_subject import candidates

def target(t, infer=None):
    rich=tv.plan(t,infer=infer);assert "".join(s for _,s in rich)==t
    q=re.search("“[^”]*”",t); lab=[r for r,v in rich for _ in v]
    return set(lab[q.start():q.end()])
def wav(samples,rate):
    b=io.BytesIO()
    with wave.open(b,"wb") as w:
        w.setparams((1,2,rate,0,"NONE","not compressed"));w.writeframes(b"\x00\x00"*samples)
    return b.getvalue()
class ThreeVoiceTest(unittest.TestCase):
    def test_lexical_syntax(self):
        for t,v in [
            ('他问：“白鹭什么时候来？”','male'),
            ('女司机转过身来，补充道：“后座也能放行李。”','female'),
            ('女孩的叔叔向她解释：“票根就在信封里。”','male'),
            ('从高处的横梁边传来“稍等片刻”。','narrator'),
            ('纸条上写着：“她说，明天见。”','narrator'),
            ('女医生在排练中喊道：“放下听筒！”','narrator'),
            ('“哪边等车？”女司机问道。','female'),
            ('站台上挂着牌子：“西口”。','narrator'),
            ('他和她齐声问：“几点？”','narrator'),
            ('她的同事问：“哪一页？”','narrator'),
            ('女医生迟迟没有答复，接着向导问：“该走哪条路？”','narrator'),
            ('“可以出门了。”爸爸拉上拉链，随后低声说道。','male'),
        ]:
            with self.subTest(t=t):self.assertEqual(target(t),{v})
    def test_lose_source_and_conflicts(self):
        self.assertEqual(target('她问：“下雪了吗？”他回答。'),{'narrator'})
        self.assertEqual(target('录音里，他低声说：“这里等。”',lambda _: [(0,900,'male')]),{'narrator'})
        self.assertEqual(target('女老师答道：“去北岸。”',lambda _: [(0,900,'male')]),{'narrator'})
        self.assertEqual(tv.plan('她说：“引文‘托人办事’不是我写的。”'),[('narrator','她说：“引文‘托人办事’不是我写的。”')])
    def test_incomplete_across_seek(self):
        self.assertEqual(tv.plan("左边那串。","他轻声说：“","”外面起了雾。"),[('male',"左边那串。")])
        self.assertEqual(tv.plan("“没有闭合"),[('narrator',"“没有闭合")])
    def test_same_evidence_at_either_side_of_utterance(self):
        t='石'*460+'。有人开口：“春天来了。灯却还亮着。”'+'雾'*460
        q=re.search('“[^”]*”',t); seen=[]
        def inference(ctx):
            m=re.search('“[^”]*”',ctx);seen.append(ctx)
            return [(m.start(),m.end(),'female')] if m else []
        for off in (q.start()+1, q.start()+5):
            sp=tv.plan(t[off:off+2],t[off-384:off],t[off+2:off+386],inference)
            self.assertEqual(sp,[('female',t[off:off+2])])
        self.assertEqual(seen[0],seen[1])
    def test_rate_mixing_and_single(self):
        class W:
            def __init__(self):self.calls=[]
            def synthesize(self,t,r,p,l,m):self.calls.append(m);return wav(2205,22050)
        w=W(); n=[]
        def normal(t):n.append(t);return wav(2400,24000)
        with patch.object(tv.EVIDENCE,'infer',return_value=()):
            b=tv.synthesize(w,'她说：“醒了。”天亮了。','','',1,1,'zh-CN','xiaoxiao_cloud',normal)
            with wave.open(io.BytesIO(b),'rb') as f:self.assertEqual((f.getframerate(),f.getnframes()),(24000,7200))
            self.assertEqual(w.calls,['three_female'])
            self.assertNotIn('她说：“醒了。”天亮了。',n)
            n.clear()
            tv.synthesize(w,'没有对话。','','',1,1,'zh-CN','auto',normal)
            self.assertEqual(n,['没有对话。'])
if __name__=='__main__':unittest.main()
