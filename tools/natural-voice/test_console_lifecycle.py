"""Console lifecycle diagnostics; random fake pairing, ephemeral loopback only."""
import http.client,json,secrets,time,threading,unittest,socket,struct
from console_lifecycle import ConsoleLifecycle
from bridge import BridgeServer
from test_three_palette_bridge import Palette,System

class StateTests(unittest.TestCase):
    def setUp(self):
        self.now=1000.;self.a=secrets.token_hex(16);self.b=secrets.token_hex(16)
        self.life=ConsoleLifecycle(lambda:None,grace=10,first_wait=30,stale=180,clock=lambda:self.now)
    def advance(self,t):self.now+=t;return self.life._tick()
    def test_quiet_claim_and_unopened(self):
        self.assertFalse(self.advance(400));self.assertFalse(self.life.managed)
        self.assertTrue(self.life.claim());self.assertFalse(self.advance(29));self.assertTrue(self.advance(2))
    def test_multiple_tabs_refresh_and_late_beacon(self):
        self.life.pulse(self.a);self.life.pulse(self.b)
        self.life.leave(self.a);self.assertFalse(self.advance(20))
        self.life.leave(self.b);self.assertFalse(self.advance(5))
        # late pulse from the closed tab cannot resurrect it; refreshed page
        # has a new id and takes over normally.
        self.assertFalse(self.life.pulse(self.b))
        new=secrets.token_hex(16);self.assertTrue(self.life.pulse(new));self.assertFalse(self.advance(20))
        self.life.leave(new);self.assertTrue(self.advance(11))
    def test_watch_survives_js_throttle_and_safe_reconnect(self):
        g=self.life.open_watch(self.a)
        self.assertFalse(self.advance(500))
        new=self.life.open_watch(self.a);self.life.leave(self.a,g)
        self.assertTrue(self.life.is_current(self.a,new));self.assertFalse(self.advance(500))
        self.life.leave(self.a,new);self.assertFalse(self.advance(9));self.assertTrue(self.advance(2))
    def test_heartbeat_stale_and_exit(self):
        self.life.pulse(self.a);self.assertFalse(self.advance(179));self.assertFalse(self.advance(2));self.assertTrue(self.advance(11))
        self.assertFalse(self.life.pulse(self.b))

class WireTests(unittest.TestCase):
    def setUp(self):
        self.key=secrets.token_hex(8).upper();self.palette=Palette();self.system=System()
        self.s=BridgeServer(('127.0.0.1',0),{'id':secrets.token_hex(16),'key':self.key},self.system,palette=self.palette)
        self.s.lifecycle.grace=.8;self.s.lifecycle.first_wait=4
        self.t=threading.Thread(target=self.s.serve_forever,daemon=True);self.t.start()
        self.csrf=self.s.console_token;self.a=secrets.token_hex(16);self.b=secrets.token_hex(16)
    def tearDown(self):
        if self.t.is_alive():self.s.shutdown();self.t.join(2)
        self.s.server_close()
    def req(self,path,body=None,headers=None):
        c=http.client.HTTPConnection("127.0.0.1",self.s.server_port,timeout=5)
        try:
            c.request("POST" if body is not None else "GET",path,None if body is None else json.dumps(body).encode(),headers or {})
            r=c.getresponse();return r.status,r.read()
        finally:c.close()
    def post(self,op,sid=None,headers=None):
        return self.req("/local/console/"+op,{"session":sid or self.a},{"X-InkReader-Console":self.csrf} if headers is None else headers)
    def test_local_only_and_health_no_claim(self):
        h=json.loads(self.req("/v1/health",headers={"Authorization":"Bearer "+self.key})[1])
        self.assertTrue(h["consoleLifecycle"]);self.assertFalse(h["consoleManaged"])
        self.assertEqual(self.post("claim")[0],403)
        self.assertEqual(self.post("pulse",headers={})[0],403)
        self.assertEqual(self.post("pulse",headers={"Host":"192.168.1.2","X-InkReader-Console":self.csrf})[0],403)
        self.assertEqual(self.post("claim",headers={"Authorization":"Bearer "+self.key})[0],403)
        gate=self.s.console_gate
        from unittest.mock import patch
        with patch("bridge.time.monotonic",return_value=1):
            expired=gate.challenge("1"*32,self.s.config["id"],self.s.server_port)["challenge"]
        with patch("bridge.time.monotonic",return_value=47):
            self.assertFalse(gate.redeem(expired+"."+gate.sign("open-v1:"+expired)))
        challenge=gate.challenge("0"*32,self.s.config["id"],self.s.server_port)["challenge"]
        ticket=challenge+"."+gate.sign("open-v1:"+challenge)
        self.assertEqual(self.post("claim",headers={"X-InkReader-Launch":ticket})[0],200)
        self.assertEqual(self.post("claim",headers={"X-InkReader-Launch":ticket})[0],403)
        self.assertTrue(json.loads(self.req("/local/status",headers={"X-InkReader-Console":self.csrf})[1])["console"]["managed"])
    def test_close_last_tab_http(self):
        self.assertEqual(self.post("pulse")[0],200)
        self.assertEqual(self.post("pulse",self.b)[0],200)
        self.post("leave",self.a);time.sleep(1.1);self.assertTrue(self.t.is_alive())
        # Beacon is permitted with CSRF in body; default pulse uses header.
        self.req("/local/console/leave",{"session":self.b,"csrf":self.csrf})
        self.assertTrue(self.t.is_alive());self.t.join(3);self.assertFalse(self.t.is_alive())
    def test_watch_snapshots_and_no_audio_starvation(self):
        c=http.client.HTTPConnection("127.0.0.1",self.s.server_port,timeout=5)
        c.request("POST","/local/console/watch",json.dumps(dict(session=self.a)).encode(),{"X-InkReader-Console":self.csrf})
        r=c.getresponse();self.assertEqual(r.status,200);self.assertEqual(r.read(len(b"data: online\n\n")),b"data: online\n\n")
        with self.s.admission_lock:
            self.assertEqual(sum(pool is self.s.watch_slots for pool in self.s.admission.values()),1)
        # All original ordinary service slots remain free even with watch.
        acquired=[self.s.slots.acquire(False) for _ in range(8)]
        self.assertTrue(all(acquired))
        for _ in acquired:self.s.slots.release()
        self.assertEqual(self.req("/v1/health",headers={"Authorization":"Bearer "+self.key})[0],200)
        # Abrupt TCP reset from browser exit, not explicit leave.
        sock=c.sock
        if sock is None:sock=r.fp.raw._sock
        try:sock.setsockopt(socket.SOL_SOCKET,socket.SO_LINGER,struct.pack("hh",1,0))
        except OSError:pass
        r.close();c.close()
        self.t.join(12);self.assertFalse(self.t.is_alive())

    def test_explicit_exit(self):
        self.assertEqual(self.post("exit")[0],409)
        self.post("pulse");self.post("pulse",self.b)
        self.assertEqual(self.post("exit")[0],200);self.t.join(3);self.assertFalse(self.t.is_alive())

if __name__=="__main__":unittest.main()
