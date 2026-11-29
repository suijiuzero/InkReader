import http.client
import json
import threading
import unittest

from bridge import BridgeServer, build_azure_ssml, private_peer, speech_language


class FakeWorker:
    models = ['auto', 'xiaoxiao', 'nanami']

    def synthesize(self, text, rate, pitch, language="auto", model="auto"):
        self.language = language
        self.model = model
        return b"RIFF" + bytes(4) + b"WAVE" + bytes(40)


class FakeCloud:
    def synthesize(self, text, rate, pitch, language, key, region, style=""):
        self.called = (text, rate, pitch, language, key, region, style)
        return b"RIFF" + bytes(4) + b"WAVE" + bytes(40)


class BridgeTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = BridgeServer(("127.0.0.1", 0), {"key": "0123456789ABCDEF", "id": "a" * 32}, FakeWorker())
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()

    def request(self, path, body=None, key="0123456789ABCDEF"):
        client = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=3)
        try:
            client.request("POST" if body is not None else "GET", path, body=body,
                           headers={"Authorization": "Bearer " + key})
            result = client.getresponse()
            return result.status, result.read()
        finally:
            client.close()

    def test_pairing_required(self):
        for path, body in [("/v1/health", None), ("/v1/speak", '{"text":"hello"}')]:
            self.assertEqual(self.request(path, body, "wrong")[0], 403)

    def test_health_identity(self):
        status, body = self.request("/v1/health")
        self.assertEqual(status, 200)
        self.assertEqual(json.loads(body)["id"], "a" * 32)
        self.assertNotIn(b"0123456789ABCDEF", body)
        self.assertEqual(json.loads(body)['models'], ['auto', 'xiaoxiao', 'nanami'])

    def test_invalid_payloads(self):
        for body in ["{", "[]", '{"text":null}', '{"text":""}', json.dumps({"text": "x" * 1201}),
                     json.dumps({"text": "hello", "rate": 99}), '{"text":"hi","pitch":NaN}']:
            self.assertEqual(self.request("/v1/speak", body)[0], 400, body[:80])

    def test_audio(self):
        status, body = self.request("/v1/speak", json.dumps({"text": "hello", "rate": 1.2, "pitch": 1}))
        self.assertEqual(status, 200)
        self.assertTrue(body.startswith(b"RIFF"))

    def test_japanese_routing_and_kanji_context(self):
        for text, hint, expected in [("今日は良い天気です。", "auto", "ja-JP"),
                                     ("東京。", "ja-JP", "ja-JP"), ("你好。", "auto", "zh-CN"),
                                     ("Hello.", "en-US", "en-US"), ("ｺﾝﾆﾁﾊ", "auto", "ja-JP")]:
            self.assertEqual(speech_language(text, hint), expected)
            status, _ = self.request('/v1/speak', json.dumps(dict(text=text, language=hint)))
            self.assertEqual(status, 200)
            self.assertEqual(self.server.worker.language, expected)
        for hint in ("ja", "../../../voice", [], None):
            self.assertEqual(self.request('/v1/speak', json.dumps(dict(text='hello', language=hint)))[0], 400)

    def test_private_networks_only(self):
        for host in ["127.0.0.1", "10.1.1.2", "192.168.2.3", "172.31.1.2"]:
            self.assertTrue(private_peer(host))
        for host in ["8.8.8.8", "172.32.1.2", "169.254.1.1", "example.com", "::1"]:
            self.assertFalse(private_peer(host))

    def test_model_selection_is_forwarded_independently_of_language(self):
        for model in ('auto', 'xiaoxiao', 'nanami'):
            for text in ('你好。', 'こんにちは。'):
                status, _ = self.request('/v1/speak', json.dumps(dict(text=text, model=model)))
                self.assertEqual(status, 200)
                self.assertEqual(self.server.worker.model, model)

    def test_invalid_model_is_rejected(self):
        for model in ('other', 'Local-Xiaoxiao', [], {}, None):
            self.assertEqual(self.request('/v1/speak', json.dumps(dict(text='hello', model=model)))[0], 400)

    def test_cloud_xiaoxiao_routing_and_ssml(self):
        cloud = FakeCloud()
        cfg = {"key": "0123456789ABCDEF", "id": "b" * 32}
        srv = BridgeServer(("127.0.0.1", 0), cfg, FakeWorker(), cloud=cloud)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        try:
            def req(method, path, body=None, host="127.0.0.1"):
                c = http.client.HTTPConnection("127.0.0.1", srv.server_port, timeout=3)
                try:
                    c.request(method, path, body=body,
                              headers={"Authorization": "Bearer 0123456789ABCDEF", "Host": f"{host}:{srv.server_port}"})
                    r = c.getresponse()
                    return r.status, r.read()
                finally:
                    c.close()

            st, bd = req("GET", "/v1/health")
            self.assertEqual(st, 200)
            self.assertNotIn("xiaoxiao_cloud", json.loads(bd)["models"])
            self.assertEqual(req("POST", "/v1/speak", json.dumps({"text": "你好", "model": "xiaoxiao_cloud"}))[0], 503)

            # Reject non-local Host for configuration console
            self.assertEqual(req("POST", "/local/azure", "azure_key=k&azure_region=eastasia", host="192.168.1.5")[0], 403)

            cfg["azure_key"] = "test-key-1234"
            cfg["azure_region"] = "eastasia"
            cfg["azure_style"] = "chat"
            st, bd = req("GET", "/v1/health")
            self.assertEqual(st, 200)
            self.assertIn("xiaoxiao_cloud", json.loads(bd)["models"])

            st, audio = req("POST", "/v1/speak", json.dumps({"text": "云端晓晓测试", "rate": 1.2, "model": "xiaoxiao_cloud"}))
            self.assertEqual(st, 200)
            self.assertTrue(audio.startswith(b"RIFF"))
            self.assertEqual(cloud.called, ("云端晓晓测试", 1.2, 1.0, "zh-CN", "test-key-1234", "eastasia", "chat"))

            ssml = build_azure_ssml("A & B <test>", 1.2, 1.0, "zh-CN", "chat")
            self.assertIn("zh-CN-XiaoxiaoNeural", ssml)
            self.assertIn("style='chat'", ssml)
            self.assertIn("A &amp; B &lt;test&gt;", ssml)
            self.assertIn("rate='+20%'", ssml)
        finally:
            srv.shutdown()
            srv.server_close()


if __name__ == "__main__":
    unittest.main()
