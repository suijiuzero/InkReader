"""Optional, owner-installed Breeze TTS 2 basic narration.
No models/voices are shipped. The unauthenticated native engine is loopback-only,
owned by this bridge, and lazily loaded. All book audio stays on the local PC.
"""
from collections import OrderedDict
from pathlib import Path
import array
import ctypes
import io
import json
import os
import re
import shutil
import socket
import subprocess
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import wave

from runtime_config import ROOT, RUNTIME, directory
from gpu_coordinator import GPU_START_LOCK, BREEZE_RESERVED

MODEL = "breeze"
SOURCE = "pc_breeze"
SAMPLE_RATE = 24000
MAX_PCM = 5_760_000
IDLE_SECONDS = 120
MAX_TEXT = 1200
CONFIG = "inkreader-breeze.json"


class BreezeFailure(RuntimeError):
    def __init__(self, code):
        super().__init__(code)
        self.code = code


def _inside(root, name):
    if not isinstance(name, str) or not name or Path(name).is_absolute():
        raise ValueError("invalid local path")
    value = (root / name).resolve(strict=True)
    if value == root or root not in value.parents:
        raise ValueError("local path escapes installation")
    return value


def discover(root=None):
    """Only a local, owner-created manifest can enable a model; no downloads."""
    if root is not None:
        roots = [Path(root)]
    else:
        explicit = directory("breeze_root", "INKREADER_BREEZE_ROOT")
        if explicit is not None:
            roots = [explicit]
        else:
            # The project's standard runtime, or one separately installed adjacent
            # model pack in the workspace collection. No recursive filesystem scan.
            roots = [RUNTIME / "breeze-runtime"]
            if len(ROOT.parents) > 3:
                roots.extend(sorted(ROOT.parents[3].glob("Breeze-TTS-2-*")))
    candidates = []
    for path in roots:
        try:
            base = path.resolve(strict=True)
            manifest = base / CONFIG
            if not manifest.is_file() or manifest.is_symlink() or not 0 < manifest.stat().st_size <= 8192:
                continue
            data = json.loads(manifest.read_text(encoding="utf-8-sig"))
            if not isinstance(data, dict) or data.get("version") != 1:
                continue
            exe = _inside(base, data["server"])
            model = _inside(base, data["model"])
            voices = _inside(base, data["voices"])
            voice = data["voice"]
            if not isinstance(voice, str) or not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", voice):
                continue
            if (not exe.is_file() or exe.name.lower() != "breeze-server.exe"
                    or not model.is_file() or model.suffix.lower() != ".gguf"
                    or not voices.is_dir() or not _inside(voices, voice + ".breeze").is_file()):
                continue
            mode = data.get("gpu_mode", "auto")
            if mode not in ("auto", "low"):
                continue
            candidates.append((base, exe, model, voices, voice, mode))
        except (OSError, ValueError, KeyError, TypeError):
            continue
    return candidates[0] if len(candidates) == 1 else None


def _gpu():
    exe = shutil.which("nvidia-smi")
    if not exe:
        raise BreezeFailure("breeze_unavailable")
    try:
        rows = subprocess.check_output(
            [exe, "--query-gpu=memory.used,memory.free,utilization.gpu", "--format=csv,noheader,nounits"],
            timeout=3, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
            stderr=subprocess.DEVNULL).decode("ascii").strip().splitlines()
        if len(rows) != 1:
            raise ValueError("ambiguous GPU")
        used, free, util = map(int, rows[0].split(","))
        return used, free, util
    except (OSError, ValueError, subprocess.SubprocessError) as exc:
        raise BreezeFailure("breeze_unavailable") from exc


def _free_ram_mib():
    if os.name == "nt":
        class Status(ctypes.Structure):
            _fields_ = [("length", ctypes.c_ulong), ("load", ctypes.c_ulong)] + [
                (x, ctypes.c_ulonglong) for x in
                ("total", "available", "total_page", "available_page", "total_virtual",
                 "available_virtual", "available_extended")]
        status = Status()
        status.length = ctypes.sizeof(status)
        if not ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(status)):
            raise OSError("memory query failed")
        return status.available // (1024 * 1024)
    return os.sysconf("SC_AVPHYS_PAGES") * os.sysconf("SC_PAGE_SIZE") // (1024 * 1024)


class NoRedirects(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


class _WindowsChildJob:
    """Windows kills the exact owned child if the bridge itself exits abruptly."""
    def __init__(self, process):
        self.handle = None
        if os.name != "nt":
            return
        from ctypes import wintypes
        kernel = ctypes.WinDLL("kernel32", use_last_error=True)
        class Basic(ctypes.Structure):
            _fields_ = [("ProcessTime", ctypes.c_longlong), ("JobTime", ctypes.c_longlong),
                        ("Flags", wintypes.DWORD), ("MinWS", ctypes.c_size_t), ("MaxWS", ctypes.c_size_t),
                        ("Limit", wintypes.DWORD), ("Affinity", ctypes.c_size_t),
                        ("Priority", wintypes.DWORD), ("Scheduling", wintypes.DWORD)]
        class Counters(ctypes.Structure):
            _fields_ = [(n, ctypes.c_ulonglong) for n in
                        ("ReadOps", "WriteOps", "OtherOps", "ReadBytes", "WriteBytes", "OtherBytes")]
        class Extended(ctypes.Structure):
            _fields_ = [("Basic", Basic), ("Io", Counters)] + [
                (n, ctypes.c_size_t) for n in ("ProcessMemory", "JobMemory", "PeakProcess", "PeakJob")]
        kernel.CreateJobObjectW.restype = wintypes.HANDLE
        kernel.CreateJobObjectW.argtypes = [ctypes.c_void_p, wintypes.LPCWSTR]
        kernel.SetInformationJobObject.argtypes = [wintypes.HANDLE, ctypes.c_int, ctypes.c_void_p, wintypes.DWORD]
        kernel.AssignProcessToJobObject.argtypes = [wintypes.HANDLE, wintypes.HANDLE]
        kernel.CloseHandle.argtypes = [wintypes.HANDLE]
        handle = kernel.CreateJobObjectW(None, None)
        if not handle:
            raise OSError("cannot own native process")
        info = Extended()
        info.Basic.Flags = 0x2000  # JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE
        if not (kernel.SetInformationJobObject(handle, 9, ctypes.byref(info), ctypes.sizeof(info))
                and kernel.AssignProcessToJobObject(handle, wintypes.HANDLE(int(process._handle)))):
            kernel.CloseHandle(handle)
            raise OSError("cannot own native process")
        self.handle, self.kernel = handle, kernel

    def close(self):
        if self.handle:
            self.kernel.CloseHandle(self.handle)
            self.handle = None


def _wav(raw, rate, pitch):
    if not raw or len(raw) % 2 or len(raw) > MAX_PCM:
        raise BreezeFailure("invalid_audio")
    if rate != 1 or pitch != 1:
        # Same independently adjustable pitch/tempo DSP as existing local neural voices.
        from experimental_neural import _wav as neural_wav
        samples = array.array("h")
        samples.frombytes(raw)
        try:
            return neural_wav({"pcm": samples, "sample_rate": SAMPLE_RATE}, rate, pitch)
        except (ImportError, ValueError, OSError, wave.Error) as exc:
            raise BreezeFailure("breeze_unavailable") from exc
    output = io.BytesIO()
    with wave.open(output, "wb") as stream:
        stream.setparams((1, 2, SAMPLE_RATE, 0, "NONE", "not compressed"))
        stream.writeframes(raw)
    return output.getvalue()


class BreezeSupervisor:
    def __init__(self, root=None, palette_busy=None):
        self.installation = discover(root)
        self.palette_busy = palette_busy or (lambda: False)
        self.lock = threading.Lock()
        self.closed = threading.Event()
        self.proc = None
        self.job = None
        self.port = None
        self.last_use = 0.0
        self.profile = None
        self.reserved = False
        self.cache = OrderedDict()
        self.cache_bytes = 0
        self.recipe_key = None
        self.stats = dict(cacheHits=0, generated=0, lastRate=None, lastPitch=None, lastChars=None)
        self.opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirects())
        self.monitor = None
        if self.installation:
            self.monitor = threading.Thread(target=self._idle_loop, daemon=True, name="breeze-idle")
            self.monitor.start()

    @property
    def available(self):
        if self.installation is None or self.closed.is_set():return False
        _,exe,model,voices,voice,_=self.installation
        try:return exe.is_file() and model.is_file() and (voices/(voice+".breeze")).is_file()
        except OSError:return False

    def snapshot(self):
        proc = self.proc
        resident = proc is not None and proc.poll() is None
        return {"available": self.available, "resident": resident,
                "profile": self.profile if resident else None, **self.stats}

    def _idle_loop(self):
        while not self.closed.wait(5):
            if self.proc is not None and time.monotonic() - self.last_use >= IDLE_SECONDS:
                self.release_idle()

    def _stop(self):
        proc, job = self.proc, self.job
        if proc is not None and proc.poll() is None:
            try:
                proc.terminate()
                proc.wait(timeout=3)
            except (OSError, subprocess.TimeoutExpired):
                try:
                    proc.kill()
                    proc.wait(timeout=3)
                except (OSError, subprocess.TimeoutExpired):
                    pass
        if job:
            job.close()
        if proc is not None and proc.poll() is None:
            # Never declare GPU free with an unconfirmed child.
            raise BreezeFailure("breeze_busy")
        self.proc = self.job = self.port = self.profile = None
        if self.reserved:
            BREEZE_RESERVED.clear()
            self.reserved = False

    def release_idle(self):
        if not self.lock.acquire(blocking=False):
            return
        try:
            if self.proc is not None:
                self._stop()
        except BreezeFailure:
            pass
        finally:
            self.lock.release()

    def close(self):
        self.closed.set()
        # A pending native request is interrupted by closing our precise child.
        proc = self.proc
        if proc is not None and proc.poll() is None:
            try:
                proc.terminate()
            except OSError:
                pass
        with self.lock:
            try:
                self._stop()
            finally:
                self.cache.clear()
                self.cache_bytes = 0
        if self.monitor and self.monitor is not threading.current_thread():
            self.monitor.join(timeout=2)

    def _open(self, path, data=None, timeout=2):
        url = "http://127.0.0.1:" + str(self.port) + path
        request = urllib.request.Request(url, data=data)
        if data is not None:
            request.add_header("Content-Type", "application/x-www-form-urlencoded")
        return self.opener.open(request, timeout=timeout)

    def _start(self):
        if not self.available:
            raise BreezeFailure("breeze_unavailable")
        if self.proc is not None and self.proc.poll() is None:
            return
        if self.proc is not None:
            self._stop()
        base, exe, model, voices, voice, mode = self.installation
        with GPU_START_LOCK:
            if self.closed.is_set() or BREEZE_RESERVED.is_set() or self.palette_busy():
                raise BreezeFailure("breeze_busy")
            try:
                used, free, util = _gpu()
                ram = _free_ram_mib()
            except (OSError, ValueError) as exc:
                raise BreezeFailure("breeze_unavailable") from exc
            # Do not force a model alongside a game, another inference job,
            # or a system already short of RAM. Low-mode uses ~2 GiB VRAM.
            if free < 2700 or used > 800 or util > 10 or ram < 3000:
                raise BreezeFailure("breeze_busy")
            low = mode == "low" or free < 3600
            with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
                sock.bind(("127.0.0.1", 0))
                self.port = sock.getsockname()[1]
            args = [str(exe), str(model), "--host", "127.0.0.1", "--port", str(self.port),
                    "--ws-port", "-1", "--voices-dir", str(voices), "--split-chars", "70"]
            if low:
                args.append("--te-cpu")
            BREEZE_RESERVED.set()
            self.reserved = True
            try:
                self.proc = subprocess.Popen(args, cwd=base, stdout=subprocess.DEVNULL,
                                             stderr=subprocess.DEVNULL,
                                             creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
                self.job = _WindowsChildJob(self.proc)
            except (OSError, ValueError) as exc:
                self._stop()
                raise BreezeFailure("breeze_unavailable") from exc
            self.profile = "low" if low else "gpu"
        deadline = time.monotonic() + 75
        try:
            while time.monotonic() < deadline and not self.closed.is_set():
                if self.proc.poll() is not None:
                    raise BreezeFailure("breeze_unavailable")
                try:
                    with self._open("/health") as reply:
                        health = json.loads(reply.read(2048))
                    if health.get("status") == "ok" and health.get("sample_rate") == SAMPLE_RATE and health.get("ws_port") == 0:
                        with self._open("/v1/voices/" + voice) as reply:
                            found = json.loads(reply.read(32_768))
                        if found.get("id") == voice and found.get("saved") is True:
                            return
                        raise BreezeFailure("breeze_unavailable")
                except (OSError, ValueError):
                    pass
                self.closed.wait(.4)
            raise BreezeFailure("breeze_timeout")
        except Exception:
            self._stop()
            raise

    def studio_recipe(self):
        """Stable local recipe receipt; never include raw paths or reference material."""
        import hashlib
        if not self.available:raise ValueError("Breeze unavailable")
        _,exe,model,voices,voice,mode=self.installation
        path=voices/(voice+".breeze")
        stat=lambda p:(p.stat().st_size,p.stat().st_mtime_ns)
        if not 0 < path.stat().st_size <= 1024*1024:raise ValueError("invalid voice receipt")
        signature=("breeze-v1",stat(exe),stat(model),hashlib.sha256(path.read_bytes()).hexdigest(),mode,2,42,70)
        return hashlib.sha256(repr(signature).encode("utf8")).hexdigest()

    def synthesize_studio(self,text,rate,pitch,reader_busy):
        if reader_busy():raise BreezeFailure("breeze_busy")
        return self.synthesize(text,rate,pitch,studio_busy=reader_busy)

    def synthesize(self, text, rate, pitch, *, studio_busy=None):
        if not self.available:
            raise BreezeFailure("breeze_unavailable")
        if not isinstance(text, str) or not text.strip() or len(text) > MAX_TEXT:
            raise BreezeFailure("request_invalid")
        if not any(c.isalnum() for c in text):
            return _wav(bytes(3840), rate, pitch)  # punctuation-only page fragment
        if not self.lock.acquire(timeout=.05 if studio_busy is not None else 40):
            raise BreezeFailure("breeze_busy")
        try:
            if self.closed.is_set():
                raise BreezeFailure("breeze_unavailable")
            if studio_busy is not None and studio_busy():raise BreezeFailure("breeze_busy")
            try:recipe=self.studio_recipe()
            except (OSError,ValueError) as exc:raise BreezeFailure("breeze_unavailable") from exc
            if recipe!=self.recipe_key:
                if self.recipe_key is not None:self._stop()
                self.cache.clear();self.cache_bytes=0;self.recipe_key=recipe
            self.stats.update(lastRate=rate,lastPitch=pitch,lastChars=len(text))
            key = (recipe, text, rate, pitch)
            if key in self.cache:
                self.last_use = time.monotonic()
                self.cache.move_to_end(key)
                self.stats["cacheHits"]+=1
                return self.cache[key]
            self._start()
            voice = self.installation[4]
            form = urllib.parse.urlencode({"text": text, "voice_id": voice, "cfg_scale": "2",
                                           "seed": "42", "split_chars": "70"}).encode()
            try:
                with self._open("/v1/audio/speech", form, 75) as reply:
                    if (reply.headers.get_content_type() != "audio/pcm"
                            or reply.headers.get("X-Sample-Rate") != str(SAMPLE_RATE)
                            or reply.headers.get("X-Sample-Format") != "s16le"):
                        raise BreezeFailure("invalid_audio")
                    raw = reply.read(MAX_PCM + 1)
                if not any(raw):
                    raise BreezeFailure("invalid_audio")
                audio = _wav(raw, rate, pitch)
            except (TimeoutError, socket.timeout) as exc:
                self._stop()
                raise BreezeFailure("breeze_timeout") from exc
            except urllib.error.HTTPError as exc:
                if exc.code == 409:
                    raise BreezeFailure("breeze_busy") from exc
                self._stop()
                raise BreezeFailure("breeze_unavailable") from exc
            except (OSError, ValueError, RuntimeError) as exc:
                self._stop()
                if isinstance(exc, BreezeFailure):
                    raise
                raise BreezeFailure("breeze_unavailable") from exc
            except Exception as exc:
                self._stop()
                raise BreezeFailure("invalid_audio") from exc
            # Keep at most 24 recently completed exact utterances, memory only.
            self.stats["generated"]+=1
            self.cache[key] = audio
            self.cache_bytes += len(audio)
            while len(self.cache) > 24 or self.cache_bytes > 12 * 1024 * 1024:
                _, removed = self.cache.popitem(last=False)
                self.cache_bytes -= len(removed)
            return audio
        finally:
            self.last_use = time.monotonic()
            self.lock.release()
