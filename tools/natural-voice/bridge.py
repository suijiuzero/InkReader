"""InkReader LAN bridge. Python 3.10+, Windows SAPI5; no third party packages."""
import base64
import hmac
import ipaddress
import json
import math
import os
from pathlib import Path
from three_voice import synthesize as synthesize_three, prewarm_status as prewarm_three, DIALOGUE_RULES_VERSION, EVIDENCE
import queue
import re
import secrets
import socket
import subprocess
import threading
import time
from console_page import render_console
from console_lifecycle import ConsoleLifecycle,SESSION_ID
from text_studio import TextStudio,StudioError,StudioRetry
from voice_profiles import ROWS,normalize_choices
from local_reference_adapter import candidate_gender
from breeze_basic import BreezeSupervisor, BreezeFailure
from basic_voice_catalog import LEGACY, default_providers, catalog as basic_catalog
VOICE_PROFILE_VERSION=3
NETWORK_DISCOVERY_VERSION=2
PLAYBACK_REPORT_VERSION=1
PC_SOURCES={"pc_xiaoxiao","pc_xiaoxiao_cloud","pc_nanami","pc_system_ja","pc_system_male","pc_system_female","pc_system","pc_system_multivoice","pc_neural","pc_breeze","pc_basic"}
SAPI_CODES={"sapi_busy","sapi_select_failed","sapi_output_failed","sapi_speak_failed","sapi_read_failed","sapi_worker_timeout","sapi_worker_protocol","invalid_audio","request_invalid","sapi_unavailable"}

class VoiceSynthesisFailure(RuntimeError):
    def __init__(self,code):super().__init__(code);self.code=code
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
MODELS = tuple(LEGACY)
BASIC_VOICE_CATALOG_VERSION = 1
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


def voice_locate_proof(config, nonce, host, port):
    """Proof of the existing key, tied to this nonce and actual listening endpoint."""
    payload=f"{MARKER}:locate-v2:{nonce}:{config['id']}:{host}:{port}".encode("ascii")
    return hmac.new(config["key"].encode("ascii"),payload,"sha256").hexdigest()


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
        self.result_local=threading.local()
        self.three_voice = False
        self.studio_guard=threading.RLock();self.studio_active=False;self.studio_preempted=False
        self.stat_lock=threading.Lock();self.stats=dict(requests=0,completed=0,failed=0,active=0,lastMs=None,lastOK=None,lastSource=None,lastFailure=None,failureReasons={})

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

    def snapshot(self):
        with self.stat_lock:
            stats=dict(self.stats);stats["failureReasons"]=dict(self.stats["failureReasons"])
        active=self.lock.locked()
        status="running" if active else "idle" if stats["lastOK"] else "failed" if stats["lastOK"] is False else "initializing"
        return dict(status=status,available=stats["lastOK"] is True,running=active,queued=max(0,stats["active"]-int(active)),
                    completed=stats["completed"],failed=stats["failed"],lastMs=stats["lastMs"],lastSource=stats["lastSource"],lastFailure=stats["lastFailure"],failureReasons=stats["failureReasons"])

    def preempt_studio(self):
        # Only terminate the owned SAPI helper while it is processing a
        # studio request. The normal reader's same helper is never targeted.
        with self.studio_guard:
            if not self.studio_active:return
            self.studio_preempted=True
            p=self.process
            if p is not None and p.poll() is None:
                try:p.kill()
                except OSError:pass

    def studio_recipe(self,voice):
        import hashlib
        if voice not in self.models and not (voice in ("three_male","three_female") and self.three_voice):
            raise ValueError("studio system voice unavailable")
        raw=(ROOT/"SapiWorker.ps1").read_bytes()
        # Bind exact adapter program and explicit requested installed voice.
        return hashlib.sha256(raw+b"\0"+voice.encode("utf8")).hexdigest()

    def synthesize_studio(self,text,rate,pitch,language="auto",model="auto"):
        return self.synthesize(text,rate,pitch,language,model,studio=True)

    def source_for_thread(self):
        return getattr(self.result_local,"source","pc_system")

    def synthesize(self,text,rate,pitch,language="auto",model="auto",studio=False):
        began=time.monotonic();ok=False;failure=None
        self.result_local.source="pc_system"
        with self.stat_lock:self.stats["requests"]+=1;self.stats["active"]+=1
        try:
            data=self._synthesize(text,rate,pitch,language,model,studio);ok=True;return data
        except VoiceSynthesisFailure as e:
            failure=e.code;raise
        except StudioRetry:
            failure="studio_preempted";raise
        except Exception:
            failure="sapi_unavailable";raise
        finally:
            with self.stat_lock:
                self.stats["active"]-=1;self.stats["completed" if ok else "failed"]+=1
                self.stats["lastOK"]=ok;self.stats["lastMs"]=round((time.monotonic()-began)*1000)
                if ok:self.stats["lastSource"]=self.source_for_thread()
                else:
                    self.stats["lastFailure"]=failure
                    counts=self.stats["failureReasons"];counts[failure]=counts.get(failure,0)+1

    def _synthesize(self, text, rate, pitch, language="auto", model="auto",studio=False):
        if not self.lock.acquire(timeout=.05 if studio else 2):
            if studio:raise StudioRetry("reader priority")
            raise VoiceSynthesisFailure("sapi_busy")
        if studio:
            with self.studio_guard:self.studio_active=True;self.studio_preempted=False
        def check_studio():
            if studio:
                with self.studio_guard:
                    if self.studio_preempted:raise StudioRetry("reader priority")
        try:
            if self.process is None or self.process.poll() is not None:self._start()
            check_studio()
            self.process.stdin.write(json.dumps({"text":text,"rate":rate,"pitch":pitch,
                "language":speech_language(text,language),"model":model})+"\n")
            self.process.stdin.flush()
            try:
                result=json.loads(self.lines.get(timeout=45))
                if not isinstance(result,dict):raise ValueError()
            except queue.Empty:
                self.close();check_studio();raise VoiceSynthesisFailure("sapi_worker_timeout")
            except (ValueError,TypeError):
                self.close();check_studio();raise VoiceSynthesisFailure("sapi_worker_protocol")
            if not result.get("ok"):
                # The worker caught a per-sentence COM/XML error and remains alive.
                # Do not kill/recreate a healthy SAPI adapter for the next sentence.
                check_studio()
                code=result.get("error")
                raise VoiceSynthesisFailure(code if code in SAPI_CODES else "sapi_unavailable")
            self.three_voice=result.get("three_voice") is True
            self.languages=result.get("languages",self.languages)
            self.models=result.get("models",self.models)
            self.last_voice=result.get("voice","")
            source=result.get("source")
            self.result_local.source=source if source in PC_SOURCES else "pc_system"
            try:
                audio=base64.b64decode(result["audio"],validate=True)
                if not 44<len(audio)<=12_000_000 or audio[:4]!=b"RIFF" or audio[8:12]!=b"WAVE":raise ValueError()
            except (ValueError,TypeError,KeyError):
                check_studio();raise VoiceSynthesisFailure("invalid_audio")
            check_studio();return audio
        except (OSError,BrokenPipeError):
            self.close();check_studio();raise VoiceSynthesisFailure("sapi_worker_protocol")
        except Exception:
            check_studio();raise
        finally:
            if studio:
                with self.studio_guard:self.studio_active=False;self.studio_preempted=False
            self.lock.release()


class ConsoleGate:
    """An ephemeral desktop credential, independent of the phone pairing."""
    def __init__(self):
        self.key = secrets.token_hex(32)
        self.lock = threading.Lock()
        self.pending = {}

    def sign(self, text):
        return hmac.new(self.key.encode("ascii"), text.encode("ascii"), "sha256").hexdigest()

    def challenge(self, nonce, identity, port):
        challenge = secrets.token_hex(24)
        now = time.monotonic()
        with self.lock:
            self.pending = {k:v for k,v in self.pending.items() if v > now}
            if len(self.pending) >= 64:
                self.pending.pop(next(iter(self.pending)))
            self.pending[challenge] = now + 45
        return dict(service=MARKER, id=identity, challenge=challenge,
                    proof=self.sign(f"owner-v1:{identity}:{port}:{nonce}:{challenge}"))

    def redeem(self, ticket):
        if not re.fullmatch(r"[a-f0-9]{48}[.][a-f0-9]{64}", ticket):
            return False
        challenge, signature = ticket.split(".")
        if not hmac.compare_digest(signature, self.sign("open-v1:" + challenge)):
            return False
        with self.lock:
            return self.pending.pop(challenge, 0) > time.monotonic()

    def publish(self, identity, port):
        if not re.fullmatch("[a-f0-9]{32}", identity):
            raise ValueError("Invalid local service identity")
        directory = Path(os.environ.get("LOCALAPPDATA", Path.home())) / "InkReaderVoice"
        directory.mkdir(mode=0o700, parents=True, exist_ok=True)
        target = directory / f"{identity}-{port}.owner"
        tmp = directory / (secrets.token_hex(16) + ".tmp")
        try:
            with os.fdopen(os.open(tmp, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), "w") as output:
                output.write(self.key)
            os.replace(tmp, target)
        finally:
            tmp.unlink(missing_ok=True)
        return target


class BridgeServer(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 32

    def __init__(self, address, config, worker, cloud=None, palette=None, studio_root=None, breeze=None, basic_providers=None):
        self.config = config
        self.worker = worker
        self.cloud = cloud or AzureCloudSynthesizer()
        self.console_gate = ConsoleGate()
        self.console_token = secrets.token_urlsafe(32)
        self.config_lock = threading.Lock()
        self.slots = threading.BoundedSemaphore(8)
        self.watch_slots=threading.BoundedSemaphore(8)
        self.admission_lock = threading.Lock()
        self.admission = {}
        self.pending_by_peer = {}
        self.telemetry_lock=threading.Lock()
        self.booted=time.monotonic()
        self.telemetry=dict(active=0,neural=0,system=0,fallback=0,failed=0,lastMode=None,lastStatus=None,lastMs=None,lastSource=None,lastBasicModel=None,lastRate=None,lastPitch=None,lastChars=None,lastFailure=None,failureReasons={})
        super().__init__(address, Handler)
        self.palette=palette
        if self.palette is None:
            try:
                from experimental_neural import NeuralPalette
                self.palette=NeuralPalette()
            except (ImportError,ValueError,RuntimeError,OSError):self.palette=None
        self.breeze=breeze if breeze is not None else BreezeSupervisor(palette_busy=getattr(self.palette,"gpu_worker_busy",None))
        providers=default_providers(self.breeze)+list(basic_providers or ())
        self.basic_providers={provider.id:provider for provider in providers}
        if len(self.basic_providers)!=len(providers) or len(providers)>32:raise ValueError("invalid basic model registry")
        self.network_lock=threading.Lock();self.network_stats=dict(udpReplies=0,udpErrors=0,tcpProofs=0,tcpRejected=0)
        self.lifecycle=ConsoleLifecycle(self.shutdown);self.lifecycle.start()
        self.studio=TextStudio(studio_root if studio_root is not None else ROOT/".runtime"/"text-studio",
            self.worker,self.palette,self.reader_busy,self.studio_system,basic_providers=self.basic_providers)

    def model_directory(self):
        available=list(getattr(self.worker,"models",["auto"]))
        if azure_credentials(self.config):available.append("xiaoxiao_cloud")
        return basic_catalog(available, self.basic_providers)

    def reader_busy(self):
        with self.telemetry_lock:return self.telemetry["active"]>0

    def studio_system(self,text,rate,pitch,voice):
        # Explicit local model only. Never send text to Azure or substitute
        # a different engine when the selected voice is unavailable.
        lang="ja-JP" if voice=="nanami" else "zh-CN" if voice in ("xiaoxiao","three_male","three_female") else speech_language(text,"auto")
        if voice not in ("auto","xiaoxiao","nanami","three_male","three_female"):raise ValueError("invalid studio system voice")
        selected=getattr(self.worker,"synthesize_studio",self.worker.synthesize)
        return selected(text,rate,pitch,lang,voice)

    def _remove_pending(self, peer):
        count = self.pending_by_peer[peer]
        if count == 1:
            del self.pending_by_peer[peer]
        else:
            self.pending_by_peer[peer] = count - 1

    def admit(self, request, peer, watch=False):
        pool = self.watch_slots if watch else self.slots
        with self.admission_lock:
            previous = self.admission.get(request)
            if previous is pool:
                return True
            if request not in self.admission or not pool.acquire(blocking=False):
                return False
            if previous is None:
                self._remove_pending(peer)
            else:
                previous.release()
            self.admission[request] = pool
            return True

    def promote_watch(self, request):
        return self.admit(request, request.getpeername()[0], watch=True)

    def record_network(self, kind):
        with self.network_lock:self.network_stats[kind]+=1

    def dashboard_snapshot(self):
        with self.telemetry_lock:telemetry=dict(self.telemetry);telemetry["failureReasons"]=dict(self.telemetry["failureReasons"])
        with self.network_lock:network=dict(self.network_stats)
        try:stats=self.palette.snapshot() if self.palette else {}
        except (AttributeError,RuntimeError):stats={}
        try:system=self.worker.snapshot()
        except (AttributeError,RuntimeError):system=dict(status="unknown",available=None,queued=0,completed=0,failed=0,lastMs=None)
        return dict(online=True,uptimeSeconds=int(time.monotonic()-self.booted),playback=telemetry,
                    system=system,engines=stats.get("engines",{}),cache=stats.get("cache",{}),
                    queueLimit=stats.get("queueLimit",24),network=network,breeze=self.breeze.snapshot(),basicVoiceModels=self.model_directory(),cloudConfigured=bool(azure_credentials(self.config)),console=self.lifecycle.snapshot())

    def server_close(self):
        try:
            if getattr(self,"lifecycle",None):self.lifecycle.close()
            if getattr(self,"studio",None):self.studio.close()
            try:
                for provider in self.basic_providers.values():
                    try:provider.engine.close()
                    except (OSError,RuntimeError):pass
            finally:
                if getattr(self,"palette",None):self.palette.close()
        finally:super().server_close()

    def process_request(self, request, address):
        peer = address[0]
        local = ipaddress.ip_address(peer).is_loopback
        with self.admission_lock:
            count = self.pending_by_peer.get(peer, 0)
            # Keep unparsed headers out of the playback and watch pools.
            if count >= (16 if local else 4) or len(self.admission) >= (56 if local else 40):
                request.close()
                return
            self.admission[request] = None
            self.pending_by_peer[peer] = count + 1
        try:
            super().process_request(request, address)
        except BaseException:
            self.release_request(request, peer)
            raise

    def release_request(self, request, peer):
        with self.admission_lock:
            pool = self.admission.pop(request)
            if pool is None:
                self._remove_pending(peer)
            else:
                pool.release()

    def process_request_thread(self, request, address):
        try:
            super().process_request_thread(request, address)
        finally:
            self.release_request(request, address[0])


class Handler(BaseHTTPRequestHandler):
    server_version = "InkReaderVoice/1"

    def setup(self):
        super().setup()
        self.connection.settimeout(4)

    def handle_one_request(self):
        # Socket timeouts alone are reset by every successful partial read.
        def expire():
            try:
                self.connection.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
        self.header_timer = threading.Timer(5, expire)
        self.header_timer.daemon = True
        self.header_timer.start()
        try:
            super().handle_one_request()
        except OSError:
            pass
        finally:
            self.header_timer.cancel()
            self.close_connection = True

    def parse_request(self):
        if not super().parse_request():
            return False
        if self.path.startswith("/v1/") and self.authorized():
            if not self.server.admit(self.request, self.client_address[0]):
                self.reply(429, {"error":"busy"})
                return False
        elif not self.console_authorized():
            # Body-based credentials (leave beacon and Azure form) must
            # also arrive within the initial unauthenticated deadline.
            return True
        self.header_timer.cancel()
        self.connection.settimeout(10)
        return True

    def console_authorized(self):
        return self.is_local_console() and hmac.compare_digest(
            self.headers.get("X-InkReader-Console", "").encode(), self.server.console_token.encode())

    def log_message(self, *_):
        pass  # No book contents, credentials, or request paths in logs.

    def reply(self, status, data, mime="application/json; charset=utf-8", headers=None):
        if not isinstance(data, bytes):
            data = json.dumps(data, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("Connection", "close")
        for k,v in (headers or {}).items():self.send_header(k,v)
        self.end_headers()
        self.wfile.write(data)

    def authorized(self):
        return private_peer(self.client_address[0]) and hmac.compare_digest(
            self.headers.get("Authorization", "").encode(), ("Bearer " + self.server.config["key"]).encode())

    def is_local_console(self):
        hosts = self.headers.get_all("Host", [])
        port = self.server.server_port
        return (ipaddress.ip_address(self.client_address[0]).is_loopback and len(hosts) == 1
                and hosts[0].lower() in (f"127.0.0.1:{port}", f"localhost:{port}"))

    def available_models(self):
        models = list(getattr(self.server.worker, "models", ["auto"]))
        if azure_credentials(self.server.config) and "xiaoxiao_cloud" not in models:
            models.append("xiaoxiao_cloud")
        for provider in self.server.basic_providers.values():
            if provider.available and provider.id not in models:models.append(provider.id)
        return models

    def studio_authorized(self):
        if not self.is_local_console():return False
        token=self.headers.get("X-InkReader-Console","")
        sid=self.headers.get("X-InkReader-Session","")
        if not hmac.compare_digest(token.encode("utf8"),self.server.console_token.encode("utf8")) or not SESSION_ID.fullmatch(sid):return False
        life=self.server.lifecycle
        with life.lock:return sid in life.sessions and not life.ending

    def studio_action(self,post=False):
        if not self.studio_authorized():
            self.reply(403,{"error":"需要已注册的本机控制台","code":"unauthorized"});return
        try:
            parsed=urllib.parse.urlsplit(self.path);operation=parsed.path.rsplit("/",1)[-1]
            studio=self.server.studio
            if post:
                length=int(self.headers.get("Content-Length","0"))
                if not 0<length<=120000:raise StudioError("请求过大或无效")
                body=json.loads(self.rfile.read(length))
                if not isinstance(body,dict):raise StudioError("无效请求")
                if operation=="create":data=studio.create(body);status=202
                elif operation=="cancel":data=studio.cancel(body.get("id"));status=200
                elif operation=="resume":data=studio.resume(body.get("id"));status=202
                elif operation=="delete":data=studio.delete(body.get("id"));status=200
                else:raise StudioError("未知操作","not_found",404)
                self.reply(status,data);return
            query=urllib.parse.parse_qs(parsed.query,keep_blank_values=True,max_num_fields=4)
            id=query.get("id",[None])[0]
            if operation=="capabilities":data=studio.capabilities()
            elif operation=="list":data=studio.listing()
            elif operation=="detail":data=studio.detail(id)
            elif operation=="status":data=studio.status(id)
            elif operation=="audio":
                fmt=query.get("format",["wav"])[0]
                f,size,mime=studio.audio_file(id,fmt)
                with f:
                    self.send_response(200);self.send_header("Content-Type",mime);self.send_header("Content-Length",str(size))
                    self.send_header("Cache-Control","no-store");self.send_header("Connection","close")
                    self.send_header("Content-Disposition","inline; filename=inkreader-studio."+fmt)
                    self.end_headers()
                    try:
                        while True:
                            chunk=f.read(65536)
                            if not chunk:break
                            self.wfile.write(chunk)
                    except (OSError,ConnectionError):pass
                return
            else:raise StudioError("未知操作","not_found",404)
            self.reply(200,data)
        except StudioError as e:self.reply(e.status,{"error":str(e),"code":e.code})
        except (ValueError,TypeError,KeyError,UnicodeError):self.reply(400,{"error":"无效工作室请求","code":"invalid_request"})
        except (OSError,RuntimeError):self.reply(503,{"error":"本地工作室暂不可用","code":"unavailable"})

    def locate_voice(self):
        # Non-sensitive discovery handshake, never an authorization grant.
        # Bind the challenge to the actual private IPv4/socket endpoint (not caller-supplied Host).
        # This prevents relaying a valid response to a different host before Bearer authentication.
        try:
            if not private_peer(self.client_address[0]) or len(self.path)>256:raise ValueError()
            parsed=urllib.parse.urlsplit(self.path)
            fields=urllib.parse.parse_qs(parsed.query,keep_blank_values=True,strict_parsing=True,max_num_fields=2)
            if set(fields)-{"nonce","id"} or any(len(x)!=1 for x in fields.values()):raise ValueError()
            nonce=fields.get("nonce",[""])[0];expected=fields.get("id",[""])[0]
            if not re.fullmatch(r"[a-f0-9]{32}",nonce):raise ValueError()
            if expected and not re.fullmatch(r"[a-f0-9]{32}",expected):raise ValueError()
            if expected and expected!=self.server.config["id"]:raise ValueError()
            host,port=self.connection.getsockname()[:2]
            if not private_peer(host) or self.headers.get("Host")!=f"{host}:{port}":raise ValueError()
            proof=voice_locate_proof(self.server.config,nonce,host,port)
        except (ValueError,OSError,TypeError,UnicodeError):
            self.server.record_network("tcpRejected");self.reply(403,{"error":"probe rejected"});return
        self.server.record_network("tcpProofs")
        self.reply(200,{"service":MARKER,"version":NETWORK_DISCOVERY_VERSION,"nonce":nonce,"id":self.server.config["id"],"host":host,"port":port,"proof":proof})

    def do_GET(self):
        if self.path.startswith("/v1/locate?"):
            self.locate_voice();return
        if self.path.startswith("/local/studio/"):
            self.studio_action();return
        if self.path.startswith("/local/launcher?") and self.is_local_console():
            query = self.path.partition("?")[2]
            if not re.fullmatch("nonce=[a-f0-9]{32}", query):
                self.reply(400, {"error":"invalid challenge"})
                return
            self.reply(200, self.server.console_gate.challenge(query[6:], self.server.config["id"], self.server.server_port))
            return
        if self.path == "/" and self.is_local_console() and not self.console_authorized():
            from console_page import BOOTSTRAP
            self.reply(200, BOOTSTRAP.encode(), "text/html; charset=utf-8", headers={
                "Referrer-Policy":"no-referrer", "X-Frame-Options":"DENY",
                "Content-Security-Policy":"default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; media-src blob:; form-action 'self'; base-uri 'none'; frame-ancestors 'none'"})
        elif self.path == "/" and self.console_authorized():
            creds=azure_credentials(self.server.config)
            page=render_console(self.server.console_token,bool(creds),
                                (self.server.config.get("azure_region") or "").strip(),
                                (self.server.config.get("azure_style") or "").strip(),AZURE_STYLES)
            self.reply(200,page.encode("utf-8"),"text/html; charset=utf-8",headers={"X-InkReader-Page":"1","X-Content-Type-Options":"nosniff","Referrer-Policy":"no-referrer","X-Frame-Options":"DENY","Content-Security-Policy":"default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; media-src blob:; form-action 'self'; base-uri 'none'; frame-ancestors 'none'"})
        elif self.path=="/local/status" and self.console_authorized():
            self.reply(200,self.server.dashboard_snapshot())
        elif self.path == "/v1/health" and self.authorized():
            self.reply(200, {"service": MARKER, "id": self.server.config["id"], "voice": "电脑语音",
                             "languages": getattr(self.server.worker, "languages", ["zh-CN", "en-US"]),
                             "models": self.available_models(), "basicVoiceCatalogVersion": BASIC_VOICE_CATALOG_VERSION,
                             "basicVoiceModels": self.server.model_directory(), "three_voice": bool(getattr(self.server.worker, "three_voice", False)),
                             "threeVoiceStatus": True,"networkDiscoveryVersion":NETWORK_DISCOVERY_VERSION,"playbackReportVersion":PLAYBACK_REPORT_VERSION,"textStudioVersion":1,"voiceProfileVersion":VOICE_PROFILE_VERSION,"dialogueRulesVersion":DIALOGUE_RULES_VERSION,"voiceProfilesReady":bool(getattr(self.server.palette,"profiles_ready",True)),"threeVoiceProfiles":getattr(self.server.palette,"profiles",{}),"consoleLifecycle":True,"consoleManaged":self.server.lifecycle.snapshot()["managed"],
                             "threeVoiceNarrators": list(getattr(self.server.palette, "narrators", ("system",))),
                             "threeVoiceCasts": list(getattr(self.server.palette, "casts", ("system",)))})
        else:
            self.reply(403, {"error": "需要配对"})

    def local_console_action(self):
        if not self.is_local_console():
            self.reply(403,{"error":"仅允许本机控制台"});return
        operation=self.path.rsplit("/",1)[-1]
        life=self.server.lifecycle
        if operation=="claim":
            if not self.server.console_gate.redeem(self.headers.get("X-InkReader-Launch", "")):
                self.reply(403, {"error":"请使用本机启动器打开"})
                return
            if not life.claim():
                self.reply(409, life.snapshot())
                return
            self.reply(200, {"token":self.server.console_token})
            return
        try:
            length=int(self.headers.get("Content-Length","0"))
            if not 0<length<=2048:raise ValueError()
            body=json.loads(self.rfile.read(length))
            if not isinstance(body,dict):raise ValueError()
            token=self.headers.get("X-InkReader-Console","")
            if operation=="leave" and not token:token=body.get("csrf","")
            if not isinstance(token,str) or not hmac.compare_digest(token.encode("utf8"),self.server.console_token.encode("utf8")):
                self.reply(403,{"error":"需要本机控制台"});return
            sid=body.get("session")
            if not isinstance(sid,str) or not SESSION_ID.fullmatch(sid):raise ValueError()
        except (ValueError,TypeError,UnicodeError):
            self.reply(400,{"error":"无效控制台请求"});return
        if operation=="pulse":
            ok=life.pulse(sid);self.reply(200 if ok else 409,life.snapshot());return
        if operation=="leave":
            life.leave(sid);self.reply(200,life.snapshot());return
        if operation=="exit":
            # Explicit button may close the whole service, but only when
            # invoked by a currently registered and authenticated local tab.
            with life.lock:registered=sid in life.sessions
            if not registered:self.reply(409,{"error":"控制台未注册"});return
            self.reply(200,{"closing":True});life.exit();return
        if operation!="watch":self.reply(404,{"error":"未知操作"});return
        if not self.server.promote_watch(self.request):
            self.reply(429,{"error":"观察连接已满，可使用普通心跳"});return
        generation=life.open_watch(sid)
        if generation is None:self.reply(409,life.snapshot());return
        try:
            self.send_response(200)
            self.send_header("Content-Type","text/event-stream; charset=utf-8")
            self.send_header("Cache-Control","no-store")
            self.send_header("Connection","close")
            self.send_header("X-Content-Type-Options","nosniff")
            self.end_headers()
            while life.is_current(sid,generation) and not life.finished.is_set():
                self.wfile.write(b"data: online\n\n");self.wfile.flush()
                if life.finished.wait(3):break
        except (OSError,ConnectionError,TimeoutError):
            pass
        finally:
            # An old stream closing after a refresh/reconnect must not end the
            # replacement generation. Explicit pagehide also removes the same id.
            life.leave(sid,generation)

    def do_POST(self):
        if self.path.startswith("/local/studio/"):
            self.studio_action(post=True);return
        if self.path.startswith("/local/console/"):
            self.local_console_action();return
        if self.path=="/local/pair-code":
            # Pairing secret is never in the initial HTML or status payload.
            # An explicit local console action plus session CSRF is required.
            token=self.headers.get("X-InkReader-Console","")
            if (not self.is_local_console() or not hmac.compare_digest(token.encode("utf8"),self.server.console_token.encode("utf8"))):
                self.reply(403,{"error":"仅允许本机控制台"});return
            self.reply(200,{"code":self.server.config["key"]});return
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

        if self.path=="/v1/voice-preview":
            if not self.authorized():
                self.reply(403,{"error":"需要配对"});return
            try:
                length=int(self.headers.get("Content-Length","0"))
                if not 0<length<=1024:raise ValueError()
                body=json.loads(self.rfile.read(length))
                if not isinstance(body,dict) or set(body)!={"engine","voice"}:raise ValueError()
                engine,voice=body["engine"],body["voice"]
                if not isinstance(engine,str) or not isinstance(voice,str) or engine not in ROWS or (voice not in ROWS[engine] and not (engine=="cosy" and candidate_gender(voice))):raise ValueError()
            except (ValueError,TypeError,KeyError,UnicodeError):
                self.reply(400,{"error":"无效试听音色"});return
            try:
                get=getattr(self.server.palette,"preview",None)
                response=getattr(self.server.palette,"preview_response",None)
                if response:audio,source=response(engine,voice)
                else:
                    audio=get(engine,voice) if get else None
                    source="local-verified-original"
                if not audio:
                    self.reply(503,{"error":"该音色真实试听尚未就绪","status":"unavailable"});return
                self.reply(200,audio,"audio/wav",headers={"X-InkReader-Preview-Source":source})
            except (ValueError,OSError,RuntimeError):
                self.reply(503,{"error":"该音色真实试听暂不可用","status":"unavailable"})
            return
        if self.path not in ("/v1/speak", "/v1/prepare-three") or not self.authorized():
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
            three = body.get("threeVoice", False)
            ready_only=body.get("threeReadyOnly",False)
            if type(ready_only) is not bool:raise ValueError()
            narrator_preset,cast_preset=body.get("threeNarrator","system"),body.get("threeCast","system")
            if narrator_preset not in ("system","qwen","cosy") or cast_preset not in ("system","qwen","cosy","mixed"):raise ValueError()
            allowed={narrator_preset,cast_preset}-{"system","mixed"}
            if cast_preset=="mixed":allowed.update(("qwen","cosy"))
            if "threeEngines" in body:
                # New clients declare an explicit allowlist: never queue or play an unselected engine.
                raw=body["threeEngines"]
                if (not isinstance(raw,list) or len(raw)>2 or
                    any(x not in ("qwen","cosy") for x in raw) or len(set(raw))!=len(raw)):raise ValueError()
                allowed=set(raw)
                if not allowed:
                    three=False;narrator_preset=cast_preset="system"
                else:
                    narrator_preset=body.get("threeNarrator","cosy" if "cosy" in allowed else "qwen")
                    cast_preset=body.get("threeCast","qwen" if "qwen" in allowed else "cosy")
                    casts={"qwen","cosy"} if cast_preset=="mixed" else {cast_preset}
                    if narrator_preset not in allowed or not casts<=allowed:raise ValueError()
            voice_choices=normalize_choices(body.get("threeVoices",{}),allowed)
            before, after = body.get("before", ""), body.get("after", "")
            if type(three) is not bool or not all(isinstance(s, str) and len(s) <= 384 for s in (before, after)):
                raise ValueError()
            if language not in LANGUAGES:
                raise ValueError()
            if not isinstance(model,str) or (model not in MODELS and model not in self.server.basic_providers):
                raise ValueError()
            rate, pitch = float(body.get("rate", 1)), float(body.get("pitch", 1))
            if not isinstance(text, str) or not text.strip() or len(text) > MAX_TEXT:
                raise ValueError()
            if not math.isfinite(rate) or not math.isfinite(pitch) or not .5 <= rate <= 2.5 or not .5 <= pitch <= 2:
                raise ValueError()
        except (ValueError, KeyError, TypeError):
            self.reply(400, {"error": "无效朗读请求"})
            return
        started=time.monotonic();speaking=self.path=="/v1/speak";succeeded=False;report={"mode":"system","status":"ready"};failure=None;actual_source="pc_system"
        if speaking:
            with self.server.telemetry_lock:self.server.telemetry["active"]+=1
        # Authenticated normal reader work takes precedence over studio-only
        # jobs, and may cancel only an owned studio operation.
        try:
            if getattr(self.server.palette,"preempt_studio",None):self.server.palette.preempt_studio()
            if speaking and getattr(self.server.worker,"preempt_studio",None):self.server.worker.preempt_studio()
        except (RuntimeError,ValueError,OSError):pass
        try:
            lang = speech_language(text, language)
            provider=self.server.basic_providers.get(model)
            if speaking:
                for other in self.server.basic_providers.values():
                    if other.id!=model:other.engine.release_idle()
            def normal(piece):
                nonlocal actual_source
                if provider is not None:
                    if not provider.available:raise VoiceSynthesisFailure("basic_unavailable")
                    try:audio=provider.engine.synthesize(piece,rate,pitch)
                    except BreezeFailure as e:raise VoiceSynthesisFailure(e.code) from e
                    except (OSError,RuntimeError,ValueError) as e:raise VoiceSynthesisFailure("basic_unavailable") from e
                    actual_source=provider.source;return audio
                if model == "xiaoxiao_cloud":
                    creds = azure_credentials(self.server.config)
                    if not creds:
                        raise RuntimeError("尚未在电脑端配置云端晓晓 API")
                    try:audio=self.server.cloud.synthesize(piece,rate,pitch,lang,*creds)
                    except Exception as e:raise VoiceSynthesisFailure("cloud_unavailable") from e
                    actual_source="pc_xiaoxiao_cloud";return audio
                audio=self.server.worker.synthesize(piece,rate,pitch,lang,model)
                source_fn=getattr(self.server.worker,"source_for_thread",None)
                actual_source=source_fn() if source_fn else "pc_system"
                if actual_source not in PC_SOURCES:actual_source="pc_system"
                return audio
            possible=(three and lang=="zh-CN" and model!="nanami" and (provider is None or provider.supports_three) and getattr(self.server.worker,"three_voice",False)
                      and narrator_preset in getattr(self.server.palette,"narrators",("system",))
                      and cast_preset in getattr(self.server.palette,"casts",("system",)))
            if self.path=="/v1/prepare-three":
                if not possible or (narrator_preset,cast_preset)==("system","system"):
                    self.reply(202,{"ready":False,"eligible":False,"status":"ineligible","retryAfterMs":0});return
                result=prewarm_three(text,before,after,rate,pitch,narrator_preset,cast_preset,self.server.palette,voice_choices)
                self.reply(202,result);return
            report={"mode":"system","status":"ready"}
            if possible:
                audio = synthesize_three(self.server.worker, text, before, after, rate, pitch, lang, model, normal,
                                         narrator_preset,cast_preset,self.server.palette,ready_only=ready_only,report=report,voice_choices=voice_choices)
            else:
                audio = normal(text)
                if three and (narrator_preset,cast_preset)!=("system","system"):
                    report.update(mode="fallback",status="ineligible" if provider is not None and not provider.supports_three else "unavailable")
            actual_source="pc_neural" if report["mode"]=="neural" else (report.get("source") or actual_source)
            if actual_source not in PC_SOURCES:actual_source="pc_system"
            headers={"X-InkReader-Voice-Mode":report["mode"],"X-InkReader-Voice-Status":report["status"],"X-InkReader-Voice-Source":actual_source}
            if provider is not None and actual_source==provider.source:headers["X-InkReader-Voice-Model"]=provider.id
            self.reply(200,audio,"audio/wav",headers=headers);succeeded=True
        except VoiceSynthesisFailure as e:
            failure=e.code;self.reply(503,{"error":"电脑语音暂不可用","code":failure})
        except Exception:
            failure="bridge_unavailable";self.reply(503,{"error":"电脑语音暂不可用","code":failure})
        finally:
            if speaking:
                with self.server.telemetry_lock:
                    stats=self.server.telemetry
                    stats["active"]-=1
                    stats[report["mode"] if succeeded else "failed"]+=1
                    stats["lastMode"]=report["mode"] if succeeded else "failed"
                    if succeeded:
                        stats["lastSource"]=actual_source
                        stats["lastBasicModel"]=model if actual_source in ("pc_basic","pc_breeze") else None
                        stats.update(lastRate=rate,lastPitch=pitch,lastChars=len(text))
                    else:
                        stats["lastFailure"]=failure
                        reasons=stats["failureReasons"];reasons[failure]=reasons.get(failure,0)+1
                    stats["lastStatus"]=report["status"] if succeeded else "unavailable"
                    stats["lastMs"]=round((time.monotonic()-started)*1000)


def discover(config, stop, port=HTTP_PORT, diagnostic=None, discovery_port=DISCOVERY_PORT, *, on_bound=None):
    # Remain bound to wildcard through Wi-Fi/phone hotspot address changes. Windows
    # can raise transient UDP errors when the route changes; the discovery worker
    # must recover without restarting the active synthesis service.
    while not stop.is_set():
        try:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as udp:
                udp.bind(("0.0.0.0", discovery_port))
                if on_bound is not None:
                    on_bound(udp.getsockname()[1])
                udp.settimeout(1)
                while not stop.is_set():
                    try:
                        data, peer = udp.recvfrom(1024)
                        request = json.loads(data)
                        if not isinstance(request,dict):continue
                        nonce=request.get("nonce","")
                        if not private_peer(peer[0]) or request.get("service")!=MARKER or not isinstance(nonce,str) or not re.fullmatch(r"[a-fA-F0-9]{32}",nonce):
                            continue
                        reply={"service":MARKER,"nonce":nonce,"id":config["id"],"port":port,"discoveryVersion":NETWORK_DISCOVERY_VERSION}
                        udp.sendto(json.dumps(reply).encode(),peer)
                        if diagnostic:diagnostic("udpReplies")
                    except (socket.timeout,ValueError,UnicodeError):continue
                    except OSError:
                        if diagnostic:diagnostic("udpErrors")
                        if stop.wait(.2):return
        except OSError:
            if diagnostic:diagnostic("udpErrors")
            if stop.wait(1):return


def bind_bridge_server(config, worker, preferred_port=None):
    last_error = None
    ports=tuple(dict.fromkeys(([preferred_port] if preferred_port else [])+list(FALLBACK_PORTS)))
    for candidate in ports:
        try:
            return BridgeServer(("0.0.0.0", candidate), config, worker)
        except OSError as exc:
            last_error = exc
    raise last_error


def main():
    import argparse
    parser=argparse.ArgumentParser(description="墨阅电脑语音服务")
    flags=parser.add_mutually_exclusive_group()
    flags.add_argument("--managed-console",action="store_true",help="首次本机控制台接管前等待30秒，关闭最后页面后退出")
    flags.add_argument("--quiet",action="store_true",help="后台常驻直到合法本机控制台打开")
    parser.add_argument("--port",type=int,help="优先沿用此前的有效端口")
    args=parser.parse_args()
    if args.port is not None and not 1<=args.port<=65535:parser.error("端口必须在1至65535")
    config = load_config()
    worker = SapiWorker()
    port_file = ROOT / ".runtime" / "port"
    preferred=args.port
    if preferred is None:
        try:
            previous=int(port_file.read_text(encoding="utf8").strip())
            if 1<=previous<=65535:preferred=previous
        except (OSError,ValueError):pass
    server = bind_bridge_server(config, worker,preferred)
    if args.managed_console:server.lifecycle.claim()
    owner_path = server.console_gate.publish(config["id"], server.server_port)
    port_file.write_text(str(server.server_port), encoding="utf-8")
    stop = threading.Event()
    discovery=threading.Thread(target=discover, args=(config, stop, server.server_port, server.record_network), daemon=True)
    discovery.start()

    def warmup():
        if stop.is_set():return
        try:
            worker.synthesize("墨阅电脑语音已就绪。", 1, 1)
        except Exception:
            pass

    warmer=threading.Thread(target=warmup, daemon=True);warmer.start()
    try:
        server.serve_forever()
    finally:
        stop.set()
        try:
            if owner_path.read_text() == server.console_gate.key:
                owner_path.unlink()
        except OSError:
            pass
        EVIDENCE.shutdown()
        server.server_close()
        worker.close()
        discovery.join(2)
        warmer.join(2)


if __name__ == "__main__":
    main()
