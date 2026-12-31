"""Diagnostics for the optional neural host provider, no new heavy inference.
Only synthetic DSP fixtures.
"""
import array,io,math,unittest,wave
from experimental_neural import _wav

def inspect(raw):
    with wave.open(io.BytesIO(raw),'rb') as w:
        assert w.getnchannels()==1 and w.getsampwidth()==2
        x=w.readframes(w.getnframes())
        return w.getframerate(),w.getnframes(),x

class Tests(unittest.TestCase):
    def test_exact_rate(self):
        src=array.array('h',[round(10000*math.sin(i*.07)) for i in range(24000)])
        rate,n,x=inspect(_wav(dict(pcm=src,sample_rate=24000),1,1))
        self.assertEqual((rate,n,x),(24000,24000,src.tobytes()))

    def test_dsp_duration(self):
        src=array.array('h',[round(10000*math.sin(i*.07)*(1-i/24000)) for i in range(24000)])
        try:import numpy,scipy
        except ImportError:self.skipTest('optional host DSP not installed')
        for rate,pitch in ((1.2,1.0),(.8,1.3),(1.0,.7),(2.5,2.0)):
            hz,n,x=inspect(_wav(dict(pcm=src,sample_rate=24000),rate,pitch))
            self.assertEqual(hz,24000)
            self.assertEqual(n,round(24000/rate))
            self.assertGreater(max(abs(v) for v in array.array('h',x)),100)

if __name__=="__main__":unittest.main()
