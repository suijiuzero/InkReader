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

    def test_cloud_config_requires_console_csrf_token(self):
        from unittest.mock import patch
        import urllib.parse
        original = dict(self.server.config)
        def post(token=None):
            data = {'action': 'clear'}
            if token is not None:
                data['csrf'] = token
            client = http.client.HTTPConnection('127.0.0.1', self.server.server_port, timeout=3)
            try:
                client.request('POST', '/local/azure', body=urllib.parse.urlencode(data),
                    headers={'Host': f'127.0.0.1:{self.server.server_port}',
                             'Origin': 'https://untrusted.invalid', 'Content-Type': 'application/x-www-form-urlencoded'})
                response = client.getresponse(); response.read(); return response.status
            finally:
                client.close()
        try:
            with patch('bridge.save_config') as saved:
                self.assertEqual(post(), 403)
                self.assertEqual(post('wrong'), 403)
                saved.assert_not_called()
            self.assertEqual(self.server.config, original)
            client = http.client.HTTPConnection('127.0.0.1', self.server.server_port, timeout=3)
            try:
                client.request('GET', '/', headers={'Host': f'127.0.0.1:{self.server.server_port}'})
                page = client.getresponse().read().decode('utf-8')
                self.assertIn(self.server.console_token, page)
            finally:
                client.close()
            with patch('bridge.save_config') as saved:
                self.assertEqual(post(self.server.console_token), 303)
                saved.assert_called_once()
            self.server.config['azure_key'] = 'fixture-key'
            self.server.config['azure_region'] = 'eastasia'
            before_failure = dict(self.server.config)
            with patch('bridge.save_config', side_effect=OSError('fixture write failure')):
                self.assertEqual(post(self.server.console_token), 400)
            self.assertEqual(self.server.config, before_failure)
        finally:
            self.server.config.clear(); self.server.config.update(original)

    def test_cloud_redirect_never_forwards_key_or_text(self):
        import urllib.request
        import urllib.error
        from http.server import BaseHTTPRequestHandler, HTTPServer
        from bridge import NoCloudRedirects
        seen = []
        class Redirect(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass
            def do_POST(self):
                seen.append(self.path)
                self.rfile.read(int(self.headers.get('Content-Length', '0')))
                self.send_response(302); self.send_header('Location', '/sink'); self.end_headers()
            def do_GET(self):
                seen.append(self.path); self.send_response(200); self.end_headers()
        server = HTTPServer(('127.0.0.1', 0), Redirect)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            request = urllib.request.Request(f'http://127.0.0.1:{server.server_port}/start', data=b'fixture text',
                headers={'Ocp-Apim-Subscription-Key': 'fixture-key'})
            with self.assertRaises(urllib.error.HTTPError) as raised:
                urllib.request.build_opener(urllib.request.ProxyHandler({}), NoCloudRedirects()).open(request, timeout=2)
            self.assertEqual(raised.exception.code, 302)
            self.assertEqual(seen, ['/start'])
        finally:
            server.shutdown(); server.server_close()

    def test_launcher_validates_service_identity(self):
        import os
        if os.name != 'nt':
            self.skipTest('Windows launcher')
        import subprocess
        import tempfile
        from pathlib import Path
        from http.server import BaseHTTPRequestHandler, HTTPServer
        reply = {'service': 'other', 'id': 'fixture-id'}
        class Health(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass
            def do_GET(self):
                data = json.dumps(reply).encode()
                self.send_response(200); self.send_header('Content-Length', str(len(data))); self.end_headers(); self.wfile.write(data)
        server = HTTPServer(('127.0.0.1', 0), Health)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            with tempfile.TemporaryDirectory(prefix='ink-voice-audit-') as folder:
                root = Path(folder)
                (root / 'config.json').write_text(json.dumps({'key': 'fixture-key', 'id': 'fixture-id'}))
                script = root / 'probe.ps1'
                script.write_text("param($launcher,$runtimeDir,[int]$port)\n"
                    "$ast=[System.Management.Automation.Language.Parser]::ParseFile($launcher,[ref]$null,[ref]$null)\n"
                    "$configPath=Join-Path $runtimeDir 'config.json'\n"
                    "foreach($name in @('Get-VoiceConfig','Get-VoiceHealth')){\n"
                    "  $fn=$ast.Find({param($node) $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq $name},$true)\n"
                    "  Invoke-Expression $fn.Extent.Text\n}\n"
                    "$health=Get-VoiceHealth $port\n[bool]$health\nif($health){[bool]$health.consoleLifecycle}\n")
                def probe():
                    return subprocess.check_output(['powershell', '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', str(script),
                        str(Path(__file__).with_name('Start-MoYueVoice.ps1')), str(root), str(server.server_port)], text=True).strip()
                self.assertEqual(probe(), 'False')
                reply['service'] = 'INKREADER_VOICE_V1'
                self.assertEqual(probe().splitlines(), ['True','False'])
                reply['consoleLifecycle'] = True
                self.assertEqual(probe().splitlines(), ['True','True'])
                reply['id'] = 'other'
                self.assertEqual(probe(), 'False')
        finally:
            server.shutdown(); server.server_close()

    def test_launcher_rejects_unowned_script_names(self):
        import os, subprocess, tempfile
        from pathlib import Path
        if os.name != 'nt':
            self.skipTest('Windows launcher')
        with tempfile.TemporaryDirectory(prefix='ink-voice-owner-audit-') as folder:
            script = Path(folder) / 'owner.ps1'
            script.write_text(r"""
param($launcher,$root)
$ast=[System.Management.Automation.Language.Parser]::ParseFile($launcher,[ref]$null,[ref]$null)
foreach($name in @('Test-ExactScriptProcess','Test-PersistentOwnedHelper')){
    $fn=$ast.Find({param($node) $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq $name},$true)
    Invoke-Expression $fn.Extent.Text
}
$bridgePath=Join-Path $root 'bridge.py'
$sapiPath=Join-Path $root 'SapiWorker.ps1'
$evidencePath=Join-Path $root 'local_evidence.py'
$p=[pscustomobject]@{Name='python.exe';CommandLine=('python.exe "'+$bridgePath+'" --port 37262')}
Test-ExactScriptProcess $p $bridgePath '^pythonw?\.exe$'
$p.CommandLine='python.exe "'+$bridgePath+'.bak"'
Test-ExactScriptProcess $p $bridgePath '^pythonw?\.exe$'
$p.CommandLine='python.exe "'+$evidencePath+'" --worker'
Test-PersistentOwnedHelper $p
$p.CommandLine='python.exe "'+$evidencePath+'" --worker2'
Test-PersistentOwnedHelper $p
$p.Name='other.exe';$p.CommandLine='other.exe "'+$bridgePath+'"'
Test-ExactScriptProcess $p $bridgePath '^pythonw?\.exe$'
""", encoding='utf8')
            result = subprocess.check_output(['powershell','-NoProfile','-ExecutionPolicy','Bypass','-File',str(script),
                str(Path(__file__).with_name('Start-MoYueVoice.ps1')),folder], text=True).strip().splitlines()
            self.assertEqual(result,['True','False','True','False','False'])

    def test_launcher_waits_for_closing_managed_instance(self):
        import os, subprocess, tempfile
        from pathlib import Path
        if os.name != 'nt':
            self.skipTest('Windows launcher')
        with tempfile.TemporaryDirectory(prefix='ink-voice-closing-audit-') as folder:
            script=Path(folder)/'closing.ps1'
            script.write_text(r"""
param($launcher)
$ast=[System.Management.Automation.Language.Parser]::ParseFile($launcher,[ref]$null,[ref]$null)
$fn=$ast.Find({param($node) $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq 'Stop-IdleManagedVoice'},$true)
Invoke-Expression $fn.Extent.Text
function Get-ExactLegacyOwner([int]$port) { [pscustomobject]@{ProcessId=1234;CreationDate='fixture'} }
function Invoke-RestMethod { param($Uri,$TimeoutSec) if($Uri -notlike '*/local/status'){throw 'Unexpected control action'}; [pscustomobject]@{console=[pscustomobject]@{closing=$true;tabs=0}} }
function Wait-OriginalVoiceExit($owner,[int]$port) { if($owner.ProcessId -ne 1234 -or $port -ne 37262){throw 'Wrong process or port'}; $true }
Stop-IdleManagedVoice 37262
""",encoding='utf8')
            result=subprocess.check_output(['powershell','-NoProfile','-ExecutionPolicy','Bypass','-File',str(script),
                str(Path(__file__).with_name('Start-MoYueVoice.ps1'))],text=True).strip()
            self.assertEqual(result,'True')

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
