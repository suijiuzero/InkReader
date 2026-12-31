"""Portable tests with synthetic PCM only. No model, book or local voice asset."""
import array,hashlib,http.client,io,json,secrets,tempfile,threading,unittest,wave
from pathlib import Path
from unittest.mock import patch
from voice_profiles import normalize_choices,ROWS,DEFAULTS,profile_rows,load_previews
from bridge import BridgeServer
from test_three_palette_bridge import System

def fixture_wav(frames=24000):
    f=io.BytesIO()
    with wave.open(f,"wb") as w:
        w.setparams((1,2,24000,0,"NONE","not compressed"))
        w.writeframes(array.array("h",[300,-600]*(frames//2)).tobytes())
    return f.getvalue()

def sha(raw):return hashlib.sha256(raw).hexdigest()

class FakePalette:
    narrators=("system","qwen","cosy")
    casts=("system","qwen","cosy","mixed")
    profiles_ready=True
    def __init__(self):
        voices={r[4] for rows in ROWS.values() for r in rows.values()}
        self.raw=fixture_wav()
        self.profiles=profile_rows(voices,{("qwen","Dylan"):self.raw})
    def preview_response(self,engine,voice):
        return (self.raw,"local-verified-original") if (engine,voice)==("qwen","Dylan") else (None,"local-verified-original")
    def close(self):pass

class VoiceTests(unittest.TestCase):
    def test_role_and_engine_constraints(self):
        self.assertEqual(normalize_choices({"qwen":{"narrator":"Dylan","male":"Eric","female":"Serena"}},{"qwen"})["qwen"]["male"],"Eric")
        for raw,allowed in [({"qwen":{"male":"Vivian"}},{"qwen"}),({"cosy":{"female":"b-calm"}},{"cosy"}),
                            ({"cosy":{"narrator":"a-calm"}},{"qwen"}),({"qwen":{"male":"unknown"}},{"qwen"}),
                            ({"qwen":{"private":"Dylan"}},{"qwen"})]:
            with self.assertRaises(ValueError):normalize_choices(raw,allowed)
        with patch("voice_profiles.candidate_gender",return_value="female"):
            self.assertEqual(normalize_choices({"cosy":{"female":"local-demo-123"}},{"cosy"})["cosy"]["female"],"local-demo-123")
            with self.assertRaises(ValueError):normalize_choices({"cosy":{"male":"local-demo-123"}},{"cosy"})

    def test_optional_preview_manifest_and_hash_check(self):
        with tempfile.TemporaryDirectory() as directory:
            base=Path(directory);folder=base/"QwenTTS"/"audio";folder.mkdir(parents=True)
            raw=fixture_wav();data=json.dumps({"segments":[dict(voice="Dylan",text="原创测试句。",start=0,end=1)]},ensure_ascii=False).encode()
            (folder/"demo.wav").write_bytes(raw);(folder/"demo.json").write_bytes(data)
            index={"qwen":dict(base_name="demo",wav_sha256=sha(raw),metadata_sha256=sha(data),text="原创测试句。")}
            self.assertEqual(load_previews(base,{"Dylan"},index),{("qwen","Dylan"):raw})
            self.assertEqual(load_previews(base,{"Dylan"},{}),{})
            index["qwen"]["wav_sha256"]="0"*64
            self.assertEqual(load_previews(base,{"Dylan"},index),{})

    def test_authenticated_catalogue_preview_and_no_text_injection(self):
        key=secrets.token_hex(8).upper();fp=FakePalette()
        server=BridgeServer(("127.0.0.1",0),{"id":secrets.token_hex(16),"key":key},System(),palette=fp)
        thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start()
        def req(path,body=None,auth=True):
            c=http.client.HTTPConnection("127.0.0.1",server.server_port,timeout=3)
            try:
                c.request("GET" if body is None else "POST",path,None if body is None else json.dumps(body).encode(),
                          {"Authorization":"Bearer "+key} if auth else {})
                r=c.getresponse();return r.status,dict(r.getheaders()),r.read()
            finally:c.close()
        try:
            status,_,raw=req("/v1/health");self.assertEqual(status,200)
            profiles=json.loads(raw)["threeVoiceProfiles"]
            self.assertEqual(profiles["qwen"]["defaults"],DEFAULTS["qwen"])
            st,h,raw=req("/v1/voice-preview",dict(engine="qwen",voice="Dylan"))
            self.assertEqual((st,raw),(200,fp.raw));self.assertEqual(h["X-InkReader-Preview-Source"],"local-verified-original")
            self.assertEqual(req("/v1/voice-preview",dict(engine="qwen",voice="Dylan"),False)[0],403)
            self.assertEqual(req("/v1/voice-preview",dict(engine="qwen",voice="Dylan",text="任意书文"))[0],400)
            self.assertEqual(req("/v1/voice-preview",dict(engine="qwen",voice="Eric"))[0],503)
        finally:
            server.shutdown();server.server_close();thread.join(2)

if __name__=="__main__":unittest.main()
