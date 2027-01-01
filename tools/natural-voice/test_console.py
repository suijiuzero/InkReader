"""Local console test uses random synthetic credentials; never reads production pairing."""
import io,http.client,json,secrets,threading,unittest
from bridge import BridgeServer
from test_three_palette_bridge import Palette,System

class ConsoleTest(unittest.TestCase):
    def setUp(self):
        self.code=secrets.token_hex(8).upper()
        self.palette=Palette()
        self.system=System()
        self.server=BridgeServer(('127.0.0.1',0),{'id':secrets.token_hex(16),'key':self.code},self.system,palette=self.palette)
        self.thread=threading.Thread(target=self.server.serve_forever,daemon=True);self.thread.start()
    def tearDown(self):
        self.server.shutdown();self.server.server_close();self.thread.join(2)
    def req(self,path,method='GET',body=None,headers=None):
        c=http.client.HTTPConnection('127.0.0.1',self.server.server_port,timeout=4)
        try:
            c.request(method,path,body,headers or {})
            r=c.getresponse();return r.status,dict(r.getheaders()),r.read()
        finally:c.close()
    def test_console_mask_auth_status(self):
        st,h,b=self.req('/')
        self.assertEqual(st,200);self.assertNotIn(self.code.encode(),b)
        self.assertNotIn(self.server.console_token.encode(),b)
        self.assertIn(b"X-InkReader-Launch",b)
        self.assertEqual(self.req("/local/status")[0],403)
        st,h,b=self.req("/",headers={"X-InkReader-Console":self.server.console_token})
        self.assertIn(b'@media(max-width:560px)',b)
        self.assertIn(b'frame-ancestors',h['Content-Security-Policy'].encode())
        self.assertIn("media-src blob:;",h['Content-Security-Policy'])
        self.assertIn("default-src 'none';",h['Content-Security-Policy'])
        st,h,b=self.req('/local/status',headers={'X-InkReader-Console':self.server.console_token})
        self.assertEqual(st,200);self.assertNotIn(self.code.encode(),b)
        doc=json.loads(b);self.assertIn('cache',doc);self.assertIn('playback',doc)
        self.assertEqual(self.req('/local/status',headers={'Host':'192.168.1.2'})[0],403)
        self.assertEqual(self.req('/local/pair-code')[0],403)
        self.assertEqual(self.req('/local/pair-code','POST')[0],403)
        self.assertEqual(self.req('/local/pair-code','POST',headers={'Host':'192.168.1.2','X-InkReader-Console':self.server.console_token})[0],403)
        self.assertEqual(json.loads(self.req('/local/pair-code','POST',headers={'X-InkReader-Console':self.server.console_token})[2]),dict(code=self.code))
    def test_pending_connections_use_separate_admission(self):
        # Exercise the admission bookkeeping without sending partial wire traffic.
        from unittest.mock import patch
        from http.server import ThreadingHTTPServer
        peer = "192.168.0.12"
        class Pending:
            closed=False
            def close(self):self.closed=True
        pending=[Pending() for _ in range(5)]
        with patch.object(ThreadingHTTPServer,"process_request"):
            for item in pending:self.server.process_request(item,(peer,0))
        self.assertTrue(pending[-1].closed)
        self.assertTrue(all(self.server.slots.acquire(False) for _ in range(8)))
        for _ in range(8):self.server.slots.release()
        for item in pending[:4]:self.server.release_request(item,peer)
        self.assertFalse(self.server.pending_by_peer)

    def test_actual_request_telemetry(self):
        b=json.dumps(dict(text='原创诊断句。',language='zh-CN')).encode('utf8')
        st,_,_=self.req('/v1/speak','POST',b,{'Authorization':'Bearer '+self.code});self.assertEqual(st,200)
        s=json.loads(self.req('/local/status',headers={'X-InkReader-Console':self.server.console_token})[2])['playback'];self.assertEqual(s['system'],1);self.assertEqual(s['active'],0);self.assertEqual(s['lastMode'],'system')
        self.palette.ready={'narrator'}
        b=json.dumps(dict(text='原创另一句。',language='zh-CN',threeVoice=True,threeNarrator='qwen')).encode('utf8')
        st,_,_=self.req('/v1/speak','POST',b,{'Authorization':'Bearer '+self.code});self.assertEqual(st,200)
        self.palette.ready.clear()
        self.req('/v1/speak','POST',b,{'Authorization':'Bearer '+self.code})
        s=json.loads(self.req('/local/status',headers={'X-InkReader-Console':self.server.console_token})[2])['playback'];self.assertEqual(s['neural'],1);self.assertEqual(s['fallback'],1)
if __name__=='__main__':unittest.main()
