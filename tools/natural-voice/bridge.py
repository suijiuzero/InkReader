"""InkReader LAN bridge. Python 3.10+, Windows SAPI5; no third party packages."""
import base64
import hmac
import ipaddress
import json
import math
import os
from pathlib import Path
import queue
import re
import secrets
import socket
import subprocess
import threading
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from xml.sax.saxutils import escape as xml_escape

ROOT = Path(__file__).resolve().parent
HTTP_PORT = 37262
FALLBACK_PORTS = (37262, 18762, 28762, 8762, 0)
DISCOVERY_PORT = 37261
MARKER = "INKREADER_VOICE_V1"
MAX_TEXT = 1200
LANGUAGES = ("auto", "zh-CN", "en-US", "ja-JP")
MODELS = ("auto", "xiaoxiao", "nanami", "xiaoxiao_cloud")
AZURE_REGION_RE = re.compile(r"^[a-z0-9-]{2,32}$")
AZURE_STYLES = ("", "chat", "affectionate", "calm", "gentle", "poetry-reading", "narration-relaxed")
KANA = re.compile(r"[\u3041-\u3096\u309d\u309e\u30a1-\u30fa\u30fd\u30fe\uff66-\uff9d]")


def speech_language(text, hint="auto"):
    # Kana wins over a stale Chinese hint; chapter hints cover Kanji-only sentences.
    return "ja-JP" if KANA.search(text) else ("zh-CN" if hint == "auto" else hint)


def private_peer(host):
    try:
        addr = ipaddress.ip_address(host)
        return addr.version == 4 and (addr.is_loopback or any(addr in net for net in (
            ipaddress.ip_network("10.0.0.0/8"), ipaddress.ip_network("172.16.0.0/12"),
            ipaddress.ip_network("192.168.0.0/16"))))
    except ValueError:
        return False


def load_config():
    folder = ROOT / ".runtime"
    folder.mkdir(exist_ok=True)
    path = folder / "config.json"
    if path.exists():
        return json.loads(path.read_text(encoding="utf-8"))
    config = {"id": secrets.token_hex(16), "key": secrets.token_hex(8).upper()}
    with path.open("x", encoding="utf-8") as stream:
        json.dump(config, stream)
    return config


def save_config(config):
    folder = ROOT / ".runtime"
    folder.mkdir(exist_ok=True)
    path = folder / "config.json"
    tmp = folder / "config.json.tmp"
    tmp.write_text(json.dumps(config, ensure_ascii=False), encoding="utf-8")
    tmp.replace(path)


def azure_credentials(config):
    key = (config.get("azure_key") or os.environ.get("AZURE_SPEECH_KEY") or "").strip()
    region = (config.get("azure_region") or os.environ.get("AZURE_SPEECH_REGION") or "").strip().lower()
    style = (config.get("azure_style") or "").strip()
    if style not in AZURE_STYLES:
        style = ""
    if not key or not AZURE_REGION_RE.match(region):
        return None
    return key, region, style


def build_azure_ssml(text, rate, pitch, language="zh-CN", style=""):
    rate_pct = int(round((max(0.5, min(2.5, float(rate))) - 1.0) * 100))
    pitch_pct = int(round((max(0.5, min(2.0, float(pitch))) - 1.0) * 50))
    prosody = (f"<prosody rate='{rate_pct:+d}%' pitch='{pitch_pct:+d}%'>"
               f"{xml_escape(text)}</prosody>")
    inner = (f"<mstts:express-as style='{xml_escape(style)}'>{prosody}</mstts:express-as>"
             if style in AZURE_STYLES and style else prosody)
    lang = language if language in ("zh-CN", "en-US", "ja-JP") else "zh-CN"
    return ("<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' "
            "xmlns:mstts='https://www.w3.org/2001/mstts' "
            f"xml:lang='{lang}'>"
            "<voice name='zh-CN-XiaoxiaoNeural'>"
            f"{inner}</voice></speak>")


class NoCloudRedirects(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        # Subscription keys and book text belong only to the configured HTTPS endpoint.
        raise urllib.error.HTTPError(req.full_url, code, "Cloud redirect refused", headers, fp)


class AzureCloudSynthesizer:
    def synthesize(self, text, rate, pitch, language, key, region, style=""):
        if not AZURE_REGION_RE.match(region) or not key:
            raise ValueError("无效的 Azure Speech 配置")
        ssml = build_azure_ssml(text, rate, pitch, language, style).encode("utf-8")
        url = f"https://{region}.tts.speech.microsoft.com/cognitiveservices/v1"
        req = urllib.request.Request(
            url, data=ssml, method="POST",
            headers={
                "Ocp-Apim-Subscription-Key": key,
                "Content-Type": "application/ssml+xml",
                "X-Microsoft-OutputFormat": "riff-24khz-16bit-mono-pcm",
                "User-Agent": "InkReaderVoiceBridge/1",
            },
        )
        with urllib.request.build_opener(NoCloudRedirects()).open(req, timeout=12) as resp:
            audio = resp.read(12_000_001)
        if not 44 < len(audio) <= 12_000_000 or audio[:4] != b"RIFF" or audio[8:12] != b"WAVE":
            raise ValueError("无效云端音频")
        return audio


class SapiWorker:
    def __init__(self):
        self.lock = threading.Lock()
        self.process = None
        self.languages = ["zh-CN", "en-US"]
        self.models = ["auto", "xiaoxiao"]
        self.last_voice = ""

    def close(self):
        if self.process:
            self.process.kill()
            self.process.wait(timeout=5)
            self.process = None

    def _start(self):
        self.close()
        self.process = subprocess.Popen(
            ["powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
             "-File", str(ROOT / "SapiWorker.ps1")], stdin=subprocess.PIPE,
            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, encoding="utf-8",
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        self.lines = queue.Queue()
        output = self.process.stdout
        lines = self.lines

        def read():
            for line in output:
                lines.put(line)
            lines.put("")
        threading.Thread(target=read, daemon=True).start()

    def synthesize(self, text, rate, pitch, language="auto", model="auto"):
        if not self.lock.acquire(timeout=2):
            raise TimeoutError("语音服务忙，请稍后重试")
        try:
            if self.process is None or self.process.poll() is not None:
                self._start()
            self.process.stdin.write(json.dumps({"text": text, "rate": rate, "pitch": pitch,
                                                 "language": speech_language(text, language), "model": model}) + "\n")
            self.process.stdin.flush()
            try:
                result = json.loads(self.lines.get(timeout=45))
                if not result.get("ok"):
                    raise RuntimeError("本地晓晓不可用，请检查 NaturalVoiceSAPIAdapter")
                self.languages = result.get("languages", self.languages)
                self.models = result.get("models", self.models)
                self.last_voice = result.get("voice", "")
                audio = base64.b64decode(result["audio"], validate=True)
                if not 44 < len(audio) <= 12_000_000 or audio[:4] != b"RIFF":
                    raise ValueError("无效音频")
                return audio
            except Exception:
                self.close()
                raise
        finally:
            self.lock.release()


class BridgeServer(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 8

    def __init__(self, address, config, worker, cloud=None):
        self.config = config
        self.worker = worker
        self.cloud = cloud or AzureCloudSynthesizer()
        self.console_token = secrets.token_urlsafe(32)
        self.config_lock = threading.Lock()
        self.slots = threading.BoundedSemaphore(8)
        super().__init__(address, Handler)

    def process_request(self, request, address):
        if not self.slots.acquire(blocking=False):
            request.close()
            return
        try:
            super().process_request(request, address)
        except Exception:
            self.slots.release()
            raise

    def process_request_thread(self, request, address):
        try:
            super().process_request_thread(request, address)
        finally:
            self.slots.release()


class Handler(BaseHTTPRequestHandler):
    server_version = "InkReaderVoice/1"

    def setup(self):
        super().setup()
        self.connection.settimeout(10)

    def log_message(self, *_):
        pass  # No book contents, credentials, or request paths in logs.

    def reply(self, status, data, mime="application/json; charset=utf-8"):
        if not isinstance(data, bytes):
            data = json.dumps(data, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(data)

    def authorized(self):
        return private_peer(self.client_address[0]) and hmac.compare_digest(
            self.headers.get("Authorization", ""), "Bearer " + self.server.config["key"])

    def is_local_console(self):
        host = self.headers.get("Host", "").split(":")[0]
        return ipaddress.ip_address(self.client_address[0]).is_loopback and host in ("127.0.0.1", "localhost")

    def available_models(self):
        models = list(getattr(self.server.worker, "models", ["auto"]))
        if azure_credentials(self.server.config) and "xiaoxiao_cloud" not in models:
            models.append("xiaoxiao_cloud")
        return models

    def do_GET(self):
        if self.path == "/" and self.is_local_console():
            key = self.server.config["key"]
            creds = azure_credentials(self.server.config)
            az_status = f"已配置（区域：{xml_escape(creds[1])}，尾号 ****{xml_escape(creds[0][-4:])}）" if creds else "未配置"
            cur_region = xml_escape((self.server.config.get("azure_region") or "").strip())
            cur_style = (self.server.config.get("azure_style") or "").strip()
            options = "".join(
                f"<option value='{s}'{' selected' if s == cur_style else ''}>{s or '默认标准'}</option>"
                for s in AZURE_STYLES
            )
            html = ("<!doctype html><meta charset=utf-8><title>墨阅 · 电脑晓晓</title>"
                    "<style>body{max-width:680px;margin:50px auto;padding:24px;background:#f8f5ef;"
                    "color:#302e29;font:17px/1.8 system-ui}code{font-size:28px;letter-spacing:3px}"
                    ".card{margin-top:28px;padding:18px;border:1px solid #ddd6c9;border-radius:12px;background:#fff}"
                    "label{display:block;margin:10px 0 4px;font-size:14px;color:#5f5a50}"
                    "input,select{width:100%;box-sizing:border-box;padding:8px 10px;font-size:15px}"
                    "button{margin-top:14px;padding:8px 18px;font-size:15px;cursor:pointer}"
                    "</style><h1>墨阅 · 电脑晓晓</h1><p>电脑语音服务已启动。</p>"
                    f"<p>配对码：<br><code>{key}</code></p>"
                    "<p>手机与电脑连接同一个 Wi-Fi，在墨阅的听书面板里选择「连接电脑晓晓」，"
                    "输入上面的配对码。以后听书会自动连接，电脑不在线时使用手机语音。</p>"
                    "<p>若自动查找失败，可填电脑的局域网 IPv4 地址。电脑需保持唤醒；"
                    "仅在可信的家庭局域网使用。文字只发送给配对电脑，语音临时文件播放后删除。</p>"
                    "<div class='card'><h2>晓晓 (云端) · Azure Speech API</h2>"
                    f"<p>当前状态：<b>{az_status}</b></p>"
                    "<form method='post' action='/local/azure'>"
                    f"<input type='hidden' name='csrf' value='{self.server.console_token}'>"
                    "<label>Azure Speech Key（留空且点清除可移除，不回显旧密钥）</label>"
                    "<input type='password' name='azure_key' autocomplete='off' placeholder='输入 Azure Speech Key'>"
                    "<label>区域 Region（如 eastasia / southeastasia / eastus）</label>"
                    f"<input type='text' name='azure_region' value='{cur_region}' placeholder='eastasia'>"
                    "<label>朗读风格（可选）</label>"
                    f"<select name='azure_style'>{options}</select>"
                    "<button type='submit' name='action' value='save'>保存云端配置</button> "
                    "<button type='submit' name='action' value='clear'>清除云端配置</button>"
                    "</form></div>")
            self.reply(200, html.encode("utf-8"), "text/html; charset=utf-8")
        elif self.path == "/v1/health" and self.authorized():
            self.reply(200, {"service": MARKER, "id": self.server.config["id"], "voice": "电脑语音",
                             "languages": getattr(self.server.worker, "languages", ["zh-CN", "en-US"]),
                             "models": self.available_models()})
        else:
            self.reply(403, {"error": "需要配对"})

    def do_POST(self):
        if self.path == "/local/azure":
            if not self.is_local_console():
                self.reply(403, {"error": "仅允许本机配置"})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 8192:
                    raise ValueError()
                form = urllib.parse.parse_qs(self.rfile.read(length).decode("utf-8"), keep_blank_values=True)
                token = (form.get("csrf") or [""])[0]
                if not hmac.compare_digest(token.encode("utf-8"), self.server.console_token.encode("utf-8")):
                    self.reply(403, {"error": "请从本机配置页面提交"})
                    return
                with self.server.config_lock:
                    action = (form.get("action") or ["save"])[0]
                    updated = dict(self.server.config)
                    if action == "clear":
                        updated.pop("azure_key", None)
                        updated.pop("azure_region", None)
                        updated.pop("azure_style", None)
                    else:
                        region = (form.get("azure_region") or [""])[0].strip().lower()
                        key = (form.get("azure_key") or [""])[0].strip() or (self.server.config.get("azure_key") or "")
                        style = (form.get("azure_style") or [""])[0].strip()
                        if not key or not AZURE_REGION_RE.match(region) or style not in AZURE_STYLES:
                            raise ValueError()
                        updated["azure_key"] = key
                        updated["azure_region"] = region
                        updated["azure_style"] = style
                    save_config(updated)
                    self.server.config = updated
                self.send_response(303)
                self.send_header("Location", "/")
                self.send_header("Connection", "close")
                self.end_headers()
            except Exception:
                self.reply(400, {"error": "无效云端配置（请填写有效 Key 和区域如 eastasia）"})
            return

        if self.path != "/v1/speak" or not self.authorized():
            self.reply(403, {"error": "需要配对"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 16000:
                raise ValueError()
            body = json.loads(self.rfile.read(length))
            text = body["text"]
            language = body.get("language", "auto")
            model = body.get("model", "auto")
            if language not in LANGUAGES:
                raise ValueError()
            if model not in MODELS:
                raise ValueError()
            rate, pitch = float(body.get("rate", 1)), float(body.get("pitch", 1))
            if not isinstance(text, str) or not text.strip() or len(text) > MAX_TEXT:
                raise ValueError()
            if not math.isfinite(rate) or not math.isfinite(pitch) or not .5 <= rate <= 2.5 or not .5 <= pitch <= 2:
                raise ValueError()
        except (ValueError, KeyError, TypeError):
            self.reply(400, {"error": "无效朗读请求"})
            return
        try:
            lang = speech_language(text, language)
            if model == "xiaoxiao_cloud":
                creds = azure_credentials(self.server.config)
                if not creds:
                    raise RuntimeError("尚未在电脑端配置云端晓晓 API")
                audio = self.server.cloud.synthesize(text, rate, pitch, lang, *creds)
            else:
                audio = self.server.worker.synthesize(text, rate, pitch, lang, model)
            self.reply(200, audio, "audio/wav")
        except Exception:
            self.reply(503, {"error": "电脑语音暂不可用"})


def discover(config, stop, port=HTTP_PORT):
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as udp:
        udp.bind(("0.0.0.0", DISCOVERY_PORT))
        udp.settimeout(1)
        while not stop.is_set():
            try:
                data, peer = udp.recvfrom(1024)
                request = json.loads(data)
                if not isinstance(request, dict):
                    continue
                nonce = request.get("nonce", "")
                if not private_peer(peer[0]) or request.get("service") != MARKER or not isinstance(nonce, str) or len(nonce) != 32:
                    continue
                reply = {"service": MARKER, "nonce": nonce, "id": config["id"], "port": port}
                udp.sendto(json.dumps(reply).encode(), peer)
            except (socket.timeout, ValueError, UnicodeError):
                continue


def bind_bridge_server(config, worker):
    last_error = None
    for candidate in FALLBACK_PORTS:
        try:
            return BridgeServer(("0.0.0.0", candidate), config, worker)
        except OSError as exc:
            last_error = exc
    raise last_error


def main():
    config = load_config()
    worker = SapiWorker()
    server = bind_bridge_server(config, worker)
    port_file = ROOT / ".runtime" / "port"
    port_file.write_text(str(server.server_port), encoding="utf-8")
    stop = threading.Event()
    threading.Thread(target=discover, args=(config, stop, server.server_port), daemon=True).start()

    def warmup():
        try:
            worker.synthesize("墨阅电脑语音已就绪。", 1, 1)
        except Exception:
            pass  # Cloud Xiaoxiao and console page remain usable even if local SAPI is unavailable.

    threading.Thread(target=warmup, daemon=True).start()
    try:
        server.serve_forever()
    finally:
        stop.set()
        server.server_close()
        worker.close()


if __name__ == "__main__":
    main()
