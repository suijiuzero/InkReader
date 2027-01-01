"""Controlled loopback tests of v2 discovery; never contacts the production port."""
import hmac,http.client,json,queue,socket,threading,time,unittest
from bridge import BridgeServer, discover, voice_locate_proof, MARKER
from test_bridge import FakeWorker

CONFIG={"id":"a"*32,"key":"0123456789ABCDEF"}
NONCE="b"*32
class FakePalette:
    profiles={}
    narrators=["system"]
    casts=["system"]
    profiles_ready=True
    def snapshot(self):return {}
    def close(self):pass

class VoiceNetwork(unittest.TestCase):
    def setUp(self):
        self.server=BridgeServer(("127.0.0.1",0),dict(CONFIG),FakeWorker(),palette=FakePalette())
        self.th=threading.Thread(target=self.server.serve_forever,daemon=True);self.th.start()
    def tearDown(self):
        self.server.shutdown();self.server.server_close();self.th.join(2)
    def request(self,path,headers=None):
        c=http.client.HTTPConnection("127.0.0.1",self.server.server_port,timeout=3)
        try:
            c.request("GET",path,headers=headers or {})
            r=c.getresponse();return r.status,json.loads(r.read())
        finally:c.close()
    def test_proof_and_legacy_pair(self):
        status,p=self.request("/v1/locate?nonce="+NONCE+"&id="+CONFIG["id"])
        self.assertEqual(status,200);self.assertEqual(p["service"],MARKER)
        self.assertEqual(p["version"],2);self.assertEqual(p["host"],"127.0.0.1")
        self.assertEqual(p["port"],self.server.server_port)
        self.assertEqual(p["id"],CONFIG["id"]);self.assertEqual(p["nonce"],NONCE)
        exact=f"{MARKER}:locate-v2:{NONCE}:{CONFIG['id']}:127.0.0.1:{self.server.server_port}".encode("ascii")
        self.assertTrue(hmac.compare_digest(p["proof"],hmac.new(CONFIG["key"].encode(),exact,"sha256").hexdigest()))
        self.assertNotIn(CONFIG["key"],json.dumps(p))
        self.assertEqual(self.request("/v1/health")[0],403)
        code,health=self.request("/v1/health",{"Authorization":"Bearer "+CONFIG["key"]})
        self.assertEqual(code,200);self.assertEqual(health["id"],CONFIG["id"]);self.assertEqual(health["networkDiscoveryVersion"],2)
    def test_invalid_probe_and_host(self):
        for path in ("/v1/locate?nonce=bad","/v1/locate?nonce="+NONCE+"&id="+"c"*32,
            "/v1/locate?nonce="+NONCE+"&nonce="+NONCE,"/v1/locate?nonce="+NONCE+"&secret=anything"):
            self.assertEqual(self.request(path)[0],403)
        self.assertEqual(self.request("/v1/locate?nonce="+NONCE,{"Host":"10.5.1.9:"+str(self.server.server_port)})[0],403)
        self.assertEqual(self.server.dashboard_snapshot()["network"]["tcpRejected"],5)
    def test_udp_unicast_without_secret(self):
        # Windows can reset the client if its first datagram beats bind().
        ready = queue.SimpleQueue()
        stop=threading.Event();counts=[]
        th=threading.Thread(target=discover,args=(CONFIG,stop,self.server.server_port,counts.append,0),
                            kwargs={"on_bound": ready.put},daemon=True)
        th.start()
        try:
            port = ready.get(timeout=5)
            with socket.socket(socket.AF_INET,socket.SOCK_DGRAM) as c:
                c.settimeout(.25);payload=json.dumps({"service":MARKER,"nonce":NONCE,"version":2}).encode()
                got=None
                for _ in range(12):
                    c.sendto(payload,("127.0.0.1",port))
                    try:got=json.loads(c.recvfrom(2048)[0]);break
                    except socket.timeout:continue
                self.assertIsNotNone(got);self.assertEqual(got["id"],CONFIG["id"]);self.assertEqual(got["port"],self.server.server_port)
                self.assertEqual(got["nonce"],NONCE);self.assertEqual(got["discoveryVersion"],2)
                self.assertNotIn(CONFIG["key"],json.dumps(got))
                # Diagnostic callback runs after sendto; finish that iteration first.
                stop.set(); th.join(2)
                self.assertIn("udpReplies",counts)
        finally:stop.set();th.join(2)
    def test_proof_vector(self):
        nonce,id,host,port="b"*32,"a"*32,"192.168.43.10",37262
        value=voice_locate_proof(CONFIG,nonce,host,port)
        for changed_host,changed_port in (("192.168.43.11",port),(host,18762)):
            self.assertNotEqual(voice_locate_proof(CONFIG,nonce,changed_host,changed_port),value)

if __name__=="__main__":unittest.main()
