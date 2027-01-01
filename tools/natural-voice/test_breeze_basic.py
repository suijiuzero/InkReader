"""Breeze selection, owner-only discovery, exact cache and LAN bridge contract."""
import io
import json
from pathlib import Path
import tempfile
import threading
import unittest
import wave
import http.client
from unittest.mock import patch

from breeze_basic import BreezeSupervisor, BreezeFailure, discover, _wav
from bridge import BridgeServer
from basic_voice_catalog import BasicProvider
from gpu_coordinator import BREEZE_RESERVED

KEY = "0123456789ABCDEF"
PCM = b"\x00\x10" * 1920
WAV = _wav(PCM, 1, 1)


def make_install(root):
    (root / "breeze-server.exe").write_bytes(b"fake")
    (root / "model.gguf").write_bytes(b"fake")
    (root / "voices").mkdir()
    (root / "voices" / "voice.breeze").write_bytes(b"fake")
    (root / "inkreader-breeze.json").write_text(json.dumps(dict(
        version=1, server="breeze-server.exe", model="model.gguf", voices="voices", voice="voice")))


class RuntimeTests(unittest.TestCase):
    def test_discovery_is_explicit_and_paths_cannot_escape(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self.assertIsNone(discover(root))
            make_install(root)
            self.assertEqual(discover(root)[4], "voice")
            p = root / "inkreader-breeze.json"
            data = json.loads(p.read_text())
            data["voice"] = "../voice"
            p.write_text(json.dumps(data))
            self.assertIsNone(discover(root))

    def test_exact_cache_and_punctuation(self):
        class Headers(dict):
            def get_content_type(self):
                return "audio/pcm"
        class Response(io.BytesIO):
            headers = Headers({"X-Sample-Rate": "24000", "X-Sample-Format": "s16le"})
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); make_install(root)
            s = BreezeSupervisor(root)
            try:
                with patch.object(s, "_start") as start, patch.object(s, "_open", return_value=Response(PCM)) as request:
                    silence = s.synthesize("。", 1, 1)
                    with wave.open(io.BytesIO(silence)) as audio:
                        self.assertEqual(audio.getnframes(), 1920)
                        self.assertFalse(any(audio.readframes(1920)))
                    start.assert_not_called()
                    self.assertEqual(s.synthesize("你好", 1, 1), WAV)
                    self.assertEqual(s.synthesize("你好", 1, 1), WAV)
                    start.assert_called_once()
                    request.assert_called_once()
                    # One exact utterance is consumed by both prefetch and retry without new inference.
                    self.assertEqual(len(s.cache), 1)
            finally:
                s.close()

    def test_other_owner_reservation_is_not_released(self):
        BREEZE_RESERVED.set()
        try:
            with tempfile.TemporaryDirectory() as tmp:
                s = BreezeSupervisor(Path(tmp))
                s.close()
                self.assertTrue(BREEZE_RESERVED.is_set())
        finally:
            BREEZE_RESERVED.clear()

    def test_absent_install_never_fakes_speech(self):
        with tempfile.TemporaryDirectory() as tmp:
            s = BreezeSupervisor(Path(tmp))
            try:
                with self.assertRaises(BreezeFailure) as result:
                    s.synthesize("你好", 1, 1)
                self.assertEqual(result.exception.code, "breeze_unavailable")
            finally:
                s.close()


class Worker:
    models = ["auto", "xiaoxiao"]
    three_voice = True
    def synthesize(self, *args):
        self.last = args
        return WAV
    def source_for_thread(self):
        return "pc_xiaoxiao"


class Palette:
    narrators = ("system",)
    casts = ("system",)
    def close(self):
        pass
    def snapshot(self):
        return {}


class TestBreeze:
    available = True
    error = None
    released = 0
    closed = False
    def snapshot(self):
        return dict(available=self.available, resident=False, profile=None)
    def synthesize(self, text, rate, pitch):
        self.last = (text, rate, pitch)
        if self.error:
            raise BreezeFailure(self.error)
        return WAV
    def release_idle(self):
        self.released += 1
    def close(self):
        self.closed = True


class BridgeTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.engine = TestBreeze()
        self.worker = Worker()
        self.future = TestBreeze()
        self.s = BridgeServer(("127.0.0.1", 0), {"id": "a"*32, "key": KEY},
                              self.worker, palette=Palette(), studio_root=Path(self.temp.name), breeze=self.engine,
                              basic_providers=[BasicProvider("future_voice","自定义基础","本地","通用目录",self.future)])
        self.thread = threading.Thread(target=self.s.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.s.shutdown()
        self.s.server_close()
        self.thread.join(2)
        self.temp.cleanup()
        self.assertTrue(self.engine.closed)
        self.assertTrue(self.future.closed)

    def call(self, path, body=None, auth=True):
        c = http.client.HTTPConnection("127.0.0.1", self.s.server_port, timeout=4)
        try:
            c.request("GET" if body is None else "POST", path,
                      None if body is None else json.dumps(body).encode(),
                      {"Content-Type": "application/json", **({"Authorization": "Bearer " + KEY} if auth else {})})
            r = c.getresponse()
            return r.status, dict(r.getheaders()), r.read()
        finally:
            c.close()

    def test_only_installed_advertised_and_auth_required(self):
        self.assertIn("breeze", json.loads(self.call("/v1/health")[2])["models"])
        self.engine.available = False
        self.assertNotIn("breeze", json.loads(self.call("/v1/health")[2])["models"])
        self.assertEqual(self.call("/v1/speak", dict(text="你好",model="breeze"), auth=False)[0], 403)

    def test_selection_and_source_and_switch_without_mutating_three_preferences(self):
        body = dict(text="你好", model="breeze", rate=1.2, pitch=.9,
                    threeVoice=True, threeNarrator="cosy", threeCast="qwen")
        status, headers, audio = self.call("/v1/speak", body)
        self.assertEqual((status, audio), (200, WAV))
        self.assertEqual(headers["X-InkReader-Voice-Source"], "pc_breeze")
        self.assertEqual(headers["X-InkReader-Voice-Status"], "ineligible")
        self.assertEqual(self.engine.last, ("你好", 1.2, .9))
        self.assertFalse(hasattr(self.worker, "last"))
        self.assertFalse(json.loads(self.call("/v1/prepare-three", body)[2])["eligible"])
        self.assertEqual(self.call("/v1/speak", dict(text="原声",model="xiaoxiao"))[1]["X-InkReader-Voice-Source"], "pc_xiaoxiao")
        self.assertEqual(self.engine.released, 1)
        self.assertEqual(self.s.dashboard_snapshot()["playback"]["lastSource"], "pc_xiaoxiao")

    def test_future_registered_model_discovery_and_metadata(self):
        status,_,raw = self.call("/v1/health")
        catalog = json.loads(raw)
        self.assertEqual(catalog["basicVoiceCatalogVersion"],1)
        self.assertIn("future_voice",catalog["models"])
        row = next(row for row in catalog["basicVoiceModels"] if row["id"]=="future_voice")
        self.assertTrue(row["available"])
        self.assertTrue(row["previewAvailable"])
        self.assertFalse(row["supportsThreeVoice"])
        self.assertFalse(any(row["id"]=="phone" for row in catalog["basicVoiceModels"]))
        status,headers,_=self.call("/v1/speak",dict(text="普通测试",model="future_voice"))
        self.assertEqual(status,200)
        self.assertEqual(headers["X-InkReader-Voice-Source"],"pc_basic")
        self.assertEqual(headers["X-InkReader-Voice-Model"],"future_voice")
        self.assertEqual(self.future.last,("普通测试",1.0,1.0))
        self.future.available=False
        self.assertEqual(self.call("/v1/speak",dict(text="普通测试",model="future_voice"))[0],503)
        self.assertEqual(self.call("/v1/speak",dict(text="普通测试",model="phone"))[0],400)

    def test_failed_breeze_not_reported_as_a_different_real_voice(self):
        self.engine.error = "breeze_busy"
        status,_,raw = self.call("/v1/speak", dict(text="你好",model="breeze"))
        self.assertEqual(status, 503)
        self.assertEqual(json.loads(raw)["code"],"breeze_busy")
        self.engine.error = None
        self.assertEqual(self.call("/v1/speak",dict(text="你好",model="breeze"))[1]["X-InkReader-Voice-Source"],"pc_breeze")
        self.assertEqual(self.s.dashboard_snapshot()["playback"]["failed"],1)


if __name__ == "__main__":
    unittest.main()
