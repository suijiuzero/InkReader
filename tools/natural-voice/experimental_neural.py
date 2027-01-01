"""Opt-in local neural palette. No downloads; HTTP callers never wait for models.
Uses the existing, independently installed V3 workers and exact verified PCM,
one durable cross-process lease. Cache misses are queued, never fabricated.
"""
from pathlib import Path
from collections import OrderedDict
import io, os, math, subprocess, time, sys, threading, wave, shutil, array, stat
from voice_profiles import ROWS,DEFAULTS,profile_rows,load_previews
import local_reference_adapter as local_refs
from runtime_config import neural_root
from gpu_coordinator import GPU_START_LOCK, BREEZE_RESERVED

BASE = neural_root()
VOICES = {
    'qwen': {'narrator':'Serena', 'male':'Uncle_Fu', 'female':'Vivian'},
    'cosy': {'narrator':'CosyVoice3 · A 舒缓', 'male':'CosyVoice3 · B 自然', 'female':'CosyVoice3 · A 自然'},
}


def _wav(piece,rate,pitch):
    """Keep the exact neural source; apply independent pitch and tempo offline.
    No synthetic voice substitution. Native PCM is unchanged at default controls.
    """
    source = piece['pcm']
    hz = piece['sample_rate']
    if not 8000 <= hz <= 48000 or not len(source) or len(source)>hz*120:
        raise ValueError('invalid neural PCM')
    if rate == 1 and pitch == 1:
        data = source.tobytes()
    else:
        # The optional host DSP is used only in this background thread. If it
        # is unavailable, mark this control combination not ready (system voice).
        import numpy as np
        from scipy.signal import resample_poly
        from fractions import Fraction
        x=np.array(source, dtype=np.float64)
        # Time stretch first. Ratio = pitch/rate, then pitch-resample.
        ratio=pitch/rate
        size=1024; hop=256; win=np.hanning(size)
        x=np.pad(x,(size//2,size+size//2))
        bins=np.fft.rfft(np.lib.stride_tricks.sliding_window_view(x,size)[::hop]*win)
        step=1/ratio
        positions=np.arange(0,len(bins)-1,step)
        out=np.zeros(hop*(len(positions)+4)+size); weights=np.zeros_like(out)
        phase=np.angle(bins[0]); advance=2*np.pi*hop*np.arange(size//2+1)/size
        for i,p in enumerate(positions):
            j=int(p); frac=p-j
            mag=(1-frac)*np.abs(bins[j])+frac*np.abs(bins[j+1])
            frame=np.fft.irfft(mag*np.exp(1j*phase),size)*win
            a=i*hop;out[a:a+size]+=frame;weights[a:a+size]+=win**2
            delta=np.angle(bins[j+1])-np.angle(bins[j])-advance
            phase+=advance+delta-2*np.pi*np.round(delta/(2*np.pi))
        stretched=np.divide(out,weights,out=np.zeros_like(out),where=weights>1e-6)
        shift=round(size//2*ratio); count=max(1,round(len(source)*ratio))
        stretched=np.pad(stretched[shift:shift+count],(0,max(0,count-len(stretched[shift:shift+count]))))
        frac=Fraction(1/pitch).limit_denominator(200)
        z=resample_poly(stretched,frac.numerator,frac.denominator)
        target=max(1,round(len(source)/rate))
        z=np.pad(z[:target],(0,max(0,target-len(z))))
        data=np.clip(z,-32768,32767).astype('<i2').tobytes()
    f=io.BytesIO()
    with wave.open(f,'wb') as w:
        w.setparams((1,2,hz,0,'NONE','not compressed'));w.writeframes(data)
    result=f.getvalue()
    if len(result)<=44 or len(result)>12_000_000: raise ValueError('WAV length')
    return result


class NeuralPalette:
    def __init__(self,base=None):
        self.base=Path(base if base is not None else os.environ.get("INKREADER_NEURAL_ROOT") or BASE).resolve()
        self.cv=threading.Condition()
        self.stopped=threading.Event()
        self.pending=OrderedDict();self.ready=OrderedDict();self.failed={}
        self._studio_keys=set();self._studio_cancelled=set()
        self.inflight=set();self.total=0;self._available=()
        self._active=None
        self._unconfirmed=None
        self._setup_complete=False
        self._disk_reader=None
        self._memory_available=None
        self._disk_slots=threading.BoundedSemaphore(2)
        self._dsp_slots=threading.BoundedSemaphore(1)
        self.cache_root=Path(__file__).resolve().parent/'.runtime'/'neural-exact-v1'

        self._profiles={};self._previews={};self._local_refs={};self._local_sig=None
        self.metrics={en:dict(prepared=0,hits=0,diskHits=0,evicted=0,failed=0,deferred=0,launches=0,lastMs=None,lastOutcome=None,lastReason=None) for en in VOICES}

        self.thread=threading.Thread(target=self._loop,daemon=True,name='local-neural-palette')
        self.thread.start()

    @property
    def narrators(self): return ['system',*self._available]
    @property
    def casts(self):
        return [*self.narrators,*(['mixed'] if set(self._available)=={'qwen','cosy'} else [])]

    @property
    def profiles(self):return self._profiles
    @property
    def profiles_ready(self):return self._setup_complete

    def preview(self,engine,voice):
        entry=self._local_refs.get(voice) if engine=='cosy' else None
        if entry:return entry.audio
        return self._previews.get((engine,voice))

    def preview_source(self,engine,voice):
        entry=self._local_refs.get(voice) if engine=='cosy' else None
        if entry:return 'local-verified-generated' if entry.generated_preview else 'local-research-reference'
        return 'local-verified-original'

    def preview_response(self,engine,voice):
        # Source label and audio must be from the same immutable snapshot even
        # when a verification is published between two HTTP requests.
        entry=self._local_refs.get(voice) if engine=='cosy' else None
        if entry:return entry.audio,('local-verified-generated' if entry.generated_preview else 'local-research-reference')
        return self._previews.get((engine,voice)),'local-verified-original'

    def _recipe(self,registry,en,voice_id,batch):
        if en=='cosy' and local_refs.is_local_voice(voice_id):
            e=self._local_refs.get(voice_id)
            if not e or not e.ready:raise ValueError('local research voice not verified')
            original=getattr(e,'base_entry',e)
            # Raw model bytes deliberately retain the original exact recipe.
            # The user-facing ID/ready key is a separate post-DSP recipe.
            return original.id,*local_refs.recipe(original,self._local_sig)
        voice=ROWS[en][voice_id][4]
        return voice,*registry.recipe(en,voice,'cuda',batch,1.)

    def _render(self,key,piece):
        raw=_wav(piece,key[3],key[4])
        if key[1]=='cosy' and local_refs.is_local_voice(key[5]):
            e=self._local_refs.get(key[5])
            if not e or not e.ready:raise ValueError('obsolete local voice render version')
            gain=getattr(e,'gain_milli',1000)
            if gain!=1000:raw=local_refs.boost_wave(raw,gain)
        return raw

    def _key(self,semantic,preset,text,rate,pitch,voice_id=None):
        if preset not in self._available or semantic not in VOICES.get(preset,{}): return None
        if not isinstance(text,str) or not any(c.isalnum() for c in text) or not 1<=len(text)<= (125 if preset=='qwen' else 160):return None
        if not all(isinstance(x,(int,float)) and math.isfinite(x) for x in (rate,pitch)):return None
        if not .5<=rate<=2.5 or not .5<=pitch<=2:return None
        selected=DEFAULTS[preset][semantic] if voice_id is None else voice_id
        if not isinstance(selected,str):return None
        option=next((v for v in self._profiles.get(preset,{}).get("voices",()) if v["id"]==selected),None)
        if not option or not option.get("synthesisReady",True):return None
        if semantic!="narrator" and option["gender"]!=semantic:return None
        return (semantic,preset,text,float(rate),float(pitch),selected)

    def _disk_hit(self,key):
        """Only bounded, verified local PCM reads. No wait for a worker lease,
        no disk writes or cache pins, no model startup. Never hold cv for I/O.
        """
        reader=self._disk_reader
        if reader is None or not self._disk_slots.acquire(blocking=False):return None
        dsp=False
        try:
            if self.stopped.is_set():return None
            if key[3:5]!=(1.0,1.0):
                dsp=self._dsp_slots.acquire(blocking=False)
                if not dsp:return None
                if self._memory_available is None or self._memory_available()<3000:return None
            piece=reader(key)
            if piece is None:return None
            # A non-default transform is CPU-only and capped to 20 seconds.
            # Larger speech is allowed via native/default persistent hit or
            # the background queue's already prepared exact transformed data.
            if dsp and len(piece['pcm'])>piece['sample_rate']*20:return None
            return self._render(key,piece)
        except (OSError,ValueError,TypeError,KeyError,RuntimeError,ImportError,MemoryError,wave.Error):
            return None
        finally:
            if dsp:self._dsp_slots.release()
            self._disk_slots.release()

    def _request(self,semantic,preset,text,rate,pitch,enqueue,voice_id=None,studio=False):
        key=self._key(semantic,preset,text,rate,pitch,voice_id)
        if key is None:return None,'unavailable',0
        with self.cv:
            if self.stopped.is_set():return None,'unavailable',0
            if not studio:
                # The original reader may independently request the identical
                # content. Promote it, so studio cancellation cannot abort it.
                self._studio_keys.discard(key);self._studio_cancelled.discard(key)
            if key in self.ready:
                self.ready.move_to_end(key)
                self.metrics[preset]['hits']+=1
                return self.ready[key],'ready',0
        disk=self._disk_hit(key)
        if disk is not None:
            with self.cv:
                if self.stopped.is_set():return None,'unavailable',0
                self.pending.pop(key,None)
                if key not in self.inflight:self._studio_keys.discard(key);self._studio_cancelled.discard(key)
                self._publish(key,disk)
                self.metrics[preset]['hits']+=1
                self.metrics[preset]['diskHits']+=1
            return disk,'ready',0
        with self.cv:
            # The background worker may have completed while we read disk.
            if self.stopped.is_set():return None,'unavailable',0
            if not studio:
                self._studio_keys.discard(key);self._studio_cancelled.discard(key)
            if key in self.ready:
                self.ready.move_to_end(key)
                self.metrics[preset]['hits']+=1
                return self.ready[key],'ready',0
            now=time.monotonic()
            if self.failed.get(key,0)>now:
                return None,'deferred',max(250,round(1000*(self.failed[key]-now)))
            if key in self.inflight:return None,'running',700
            if key in self.pending:
                if now-self.pending[key]<=120:return None,'queued',700
                # Repeated poll does not extend the life of stale work.
                self.pending.pop(key,None)
                if not enqueue:return None,'deferred',1000
            if not enqueue:return None,'deferred',1000
            if studio:
                self._studio_keys.intersection_update(set(self.pending)|self.inflight)
                self._studio_cancelled.intersection_update(self._studio_keys)
                # Never enqueue behind or in parallel with reader work.
                if any(k not in self._studio_keys for k in self.pending) or any(k not in self._studio_keys for k in self.inflight):
                    return None,'reader_busy',1000
                if self._studio_keys and key not in self._studio_keys:return None,'reader_busy',1000
                self._studio_keys.add(key);self._studio_cancelled.discard(key)
            self.failed.pop(key,None)
            self.pending[key]=now
            # Keep latest context on overflow; expired queued work cannot
            # permanently displace the new lookahead window.
            while len(self.pending)>24:
                old,_=self.pending.popitem(last=False)
                self.metrics[old[1]]['evicted']+=1
                self._studio_keys.discard(old);self._studio_cancelled.discard(old)
            self.cv.notify()
            return None,'queued',700

    def try_piece(self,semantic,preset,text,rate,pitch,voice_id=None):
        return self._request(semantic,preset,text,rate,pitch,True,voice_id)[0]

    def lookup_piece(self,semantic,preset,text,rate,pitch,voice_id=None):
        # Playback's ready-only path must never add a late/old chunk to
        # the neural compute queue. Exact persistent PCM is also eligible.
        return self._request(semantic,preset,text,rate,pitch,False,voice_id)[0]

    def piece_status(self,semantic,preset,text,rate,pitch,enqueue=False,voice_id=None):
        _,status,retry=self._request(semantic,preset,text,rate,pitch,enqueue,voice_id)
        return status,retry

    def studio_recipe(self,preset,voice_id):
        # Exact runtime/model/voice recipe identity for durable studio resume.
        key=self._key("narrator",preset,"本地语音",1,1,voice_id)
        if key is None:raise ValueError("studio voice unavailable")
        voice,model,settings=self._recipe(self._registry,preset,voice_id,1)
        import hashlib,json
        return hashlib.sha256(json.dumps(dict(engine=preset,wireVoice=voice_id,voice=voice,model=model,settings=settings),
            sort_keys=True,ensure_ascii=False,separators=(",",":")).encode("utf8")).hexdigest()

    def studio_piece(self,preset,text,rate,pitch,voice_id):
        return self._request("narrator",preset,text,rate,pitch,True,voice_id,studio=True)

    def cancel_studio_piece(self,preset,text,rate,pitch,voice_id):
        key=self._key("narrator",preset,text,rate,pitch,voice_id)
        if key is None:return
        with self.cv:
            if key not in self._studio_keys:return
            if key in self.inflight:self._studio_cancelled.add(key)
            else:
                self.pending.pop(key,None);self._studio_keys.discard(key);self._studio_cancelled.discard(key)
            self.cv.notify_all()

    def preempt_studio(self):
        """Called only by authenticated original reading requests. Never
        cancel ordinary work, even if it was originally identical studio PCM."""
        with self.cv:
            for key in tuple(self._studio_keys):
                if key in self.inflight:self._studio_cancelled.add(key)
                else:
                    self.pending.pop(key,None);self._studio_keys.discard(key);self._studio_cancelled.discard(key)
            self.cv.notify_all()

    def snapshot(self):
        """Numeric, role-free, manuscript-free local dashboard snapshot."""
        with self.cv:
            now=time.monotonic()
            result={}
            for en in VOICES:
                queued=sum(k[1]==en and now-t<=120 for k,t in self.pending.items())
                preparing=sum(k[1]==en and k not in self.ready for k in self.inflight)
                ready=sum(k[1]==en for k in self.ready)
                deferred=sum(k[1]==en and t>now for k,t in self.failed.items())
                active=self._active is not None and self._active[0]==en and self._active[1].poll() is None
                available=en in self._available
                status=('initializing' if not self._setup_complete else 'unavailable' if not available
                        else 'running' if active else 'preparing' if preparing else 'queued' if queued
                        else 'failed' if deferred and self.metrics[en]['lastOutcome']=='failed'
                        else 'deferred' if deferred else 'idle')
                result[en]=dict(available=available,status=status,queued=queued,preparing=preparing,
                                cached=ready,retrying=deferred,running=bool(active),**self.metrics[en])
            return dict(engines=result,cache=dict(entries=len(self.ready),bytes=self.total,limitBytes=24*1024*1024,
                                                   limitEntries=40),queueLimit=24)

    def close(self):
        self.stopped.set()
        with self.cv:self.pending.clear();self.cv.notify_all()
        # Established supervisor first gets its ordinary cancellation window.
        # If its join is delayed, only our exact Popen object is signalled.
        # Never release a durable lease while a retained worker is still alive.
        self.thread.join(timeout=5)
        while True:
            with self.cv:
                proc=self._active[1] if self._active else None
                pending_session=self._unconfirmed
            if proc is not None and proc.poll() is None:
                try:proc.terminate();proc.wait(timeout=3)
                except (OSError,subprocess.TimeoutExpired):
                    try:proc.kill();proc.wait(timeout=3)
                    except (OSError,subprocess.TimeoutExpired):pass
            if pending_session is not None:
                session,owned=pending_session
                if owned is None or owned.poll() is not None:
                    try:
                        if owned is not None:session.child_exit_ack(owned)
                        if session.close():
                            with self.cv:self._unconfirmed=None
                    except (OSError,ValueError,RuntimeError):pass
            if not self.thread.is_alive() and (proc is None or proc.poll() is not None):break
            self.thread.join(timeout=3)
        with self.cv:self.ready.clear();self.failed.clear();self.total=0

    def _publish(self,key,audio):
        with self.cv:
            if self.stopped.is_set():return
            if key in self.ready:self.total-=len(self.ready.pop(key))
            self.ready[key]=audio;self.total+=len(audio);self.metrics[key[1]]['prepared']+=1
            while self.total>24*1024*1024 or len(self.ready)>40:
                old,v=self.ready.popitem(last=False); self.total-=len(v);self.metrics[old[1]]['evicted']+=1
            self.failed.pop(key,None)

    def _retry(self,key):
        with self.cv:
            self.failed[key]=time.monotonic()+12
            while len(self.failed)>64:self.failed.pop(next(iter(self.failed)))

    def gpu_worker_busy(self):
        with self.cv:
            return (self._active is not None and self._active[1].poll() is None) or self._unconfirmed is not None

    def _gpu_idle(self):
        if BREEZE_RESERVED.is_set():return False
        exe=shutil.which('nvidia-smi')
        if not exe:return False
        def ask(*args):
            return subprocess.check_output([exe,*args,'--format=csv,noheader,nounits'],timeout=2,
                     creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0),stderr=subprocess.DEVNULL).decode('ascii').strip()
        try:
            rows=ask('--query-gpu=memory.used,utilization.gpu').splitlines()
            return len(rows)==1 and len(rows[0].split(','))==2 and all(int(x.strip())<=y for x,y in zip(rows[0].split(','),(128,8))) and not ask('--query-compute-apps=pid')
        except Exception:return False

    def _loop(self):
        try:
            if not self.base.is_dir() or self.base.is_symlink():
                self._setup_complete=True;return
            # Only the known local experiment installation; no user-supplied paths handled by HTTP.
            if str(self.base) not in sys.path:sys.path.insert(0,str(self.base))
            try:
                from engine_recipe_v3 import metadata_ready_candidates
                from pcm_cache_v2 import PCMCacheV2,unpack,read_regular,FILE_MAX,MARKER
                from progressive_audio_protocol import key_for,text_sha
                from progressive_synthesis_client_v3 import run_leased_supervised
                from local_heavy_lease import LocalHeavyLease
                from local_reasoner import memory_available
            finally:
                pass  # V3 performs lazy sibling imports during inference/cache verification.
            available,_,registry=metadata_ready_candidates()
            verified_available=tuple(e for e,voices in VOICES.items() if set(voices.values())<=set(available))
            self._registry=registry
            original_cache=self.base/'ExactPCMCacheV3'
            cache=None
            def read_exact(root,r,limit):
                try:
                    # Refuse symlink/junction cache roots and unowned file
                    # directories; individual file read rejects any reparse.
                    flags=getattr(root.lstat(),'st_file_attributes',0)
                    if root.is_symlink() or flags & getattr(stat,'FILE_ATTRIBUTE_REPARSE_POINT',0x400):return None
                    if read_regular(root/'.dusheng-pcm-cache-v2',256)!=MARKER:return None
                    meta,pcm=unpack(read_regular(root/(r['cache_key']+'.pcmb'),limit),r)
                    return dict(pcm=pcm,sample_rate=meta['rate'])
                except (OSError,ValueError,TypeError,KeyError,EOFError,wave.Error):return None
            def from_disk(r,limit):
                # The InkReader durable cache takes precedence. Neither it nor
                # the old research cache is touched/locked on fast playback.
                return read_exact(self.cache_root,r,limit) or read_exact(original_cache,r,limit)
            def row_for(k,seq=0):
                semantic,en,text,rate,pitch,voice_id=k
                batch=4 if en=='qwen' and semantic!='narrator' else 1
                voice,model,settings=self._recipe(registry,en,voice_id,batch)
                return dict(seq=seq,text=text,voice=voice,model=model,settings=settings,
                            text_sha=text_sha(text),cache_key=key_for(text,voice,model,settings))
            def get_piece(r):return from_disk(r,FILE_MAX)
            self._disk_reader=lambda k:from_disk(row_for(k),min(FILE_MAX,4*1024*1024))
            self._memory_available=memory_available
            self._previews=load_previews(self.base,set(available))
            # Only InkReader's reference directory, not a crawl of user files.
            # Refresh after a local verifier publishes real evidence atomically.
            stamp=None
            if 'cosy' in verified_available:
                try:self._local_sig=local_refs.runtime_signature(registry)
                except (OSError,ValueError,RuntimeError):pass
            def update_refs():
                nonlocal stamp
                try:
                    files=list(local_refs.ROOT.iterdir()) if local_refs.ROOT.is_dir() and not local_refs.ROOT.is_symlink() else []
                    current=tuple(sorted((p.name,p.stat().st_mtime_ns,p.stat().st_size) for p in files if p.name=='manifest.json' or p.suffix in ('.wav','.pt','.json')))
                except OSError:current=()
                if current==stamp:return
                stamp=current
                refs=local_refs.with_gain(local_refs.load_entries(signature=self._local_sig)) if 'cosy' in verified_available else {}
                with self.cv:
                    # A gain revision is a new selected output voice. Never
                    # let old unadjusted rendered bytes survive as a new hit.
                    def stale(k):
                        return k[1]=='cosy' and local_refs.is_local_voice(k[5]) and k[5] not in refs
                    for k in tuple(self.pending):
                        if stale(k):self.pending.pop(k,None)
                    for k in tuple(self.ready):
                        if stale(k):self.total-=len(self.ready.pop(k))
                    for k in tuple(self.failed):
                        if stale(k):self.failed.pop(k,None)
                    self._local_refs=refs
                    self._profiles=profile_rows(set(available),self._previews,refs)
                    self._available=tuple(en for en in verified_available if en in self._profiles)
            update_refs()
            last_ref_check=time.monotonic()
            self._setup_complete=True
            if not self._available:return
        except Exception:
            self._setup_complete=True;return
        # The worker verifies models and exact recipe again before generation.
        while not self.stopped.is_set():
            if time.monotonic()-last_ref_check>5:
                try:update_refs()
                except (OSError,ValueError,RuntimeError):pass
                last_ref_check=time.monotonic()
            with self.cv:
                if not self.pending:self.cv.wait(timeout=.4);continue
                now=time.monotonic()
                for k,t in tuple(self.pending.items()):
                    if now-t>120:
                        self.pending.pop(k);self.metrics[k[1]]['evicted']+=1
                        self._studio_keys.discard(k);self._studio_cancelled.discard(k)
                if not self.pending:continue
                first=next((k for k in self.pending if k not in self._studio_keys),next(iter(self.pending))); engine=first[1]
                studio_batch=first in self._studio_keys
                batch=4 if engine=='qwen' and first[0]!='narrator' else 1
                use_local=engine=='cosy' and local_refs.is_local_voice(first[5])
                keys=[k for k in self.pending if (k in self._studio_keys)==studio_batch and k[1]==engine and (4 if engine=='qwen' and k[0]!='narrator' else 1)==batch
                      and ((engine=='cosy' and local_refs.is_local_voice(k[5]))==use_local)][:1 if studio_batch else 4]
                for k in keys:self.pending.pop(k);self.inflight.add(k)
            started=time.monotonic();guard_failed=False;guard_reason=None
            try:
                pairs=[];plan=[];distinct={}
                for k in keys:
                    semantic,eng,text,rate,pitch,voice_id=k
                    voice,model,settings=self._recipe(registry,eng,voice_id,batch)
                    cache_key=key_for(text,voice,model,settings)
                    if cache_key not in distinct:
                        row=dict(seq=len(plan),text=text,voice=voice,model=model,settings=settings,text_sha=text_sha(text),cache_key=cache_key)
                        distinct[cache_key]=row;plan.append(row)
                    pairs.append((k,distinct[cache_key]))
                # Only create InkReader's dedicated new cache when a real
                # request arrives. Keep all research PCM bundles read-only.
                if cache is None:
                    cache=PCMCacheV2(self.cache_root)
                def publish_available():
                    for k,r in pairs:
                        with self.cv:
                            if k in self.ready:continue
                        x=get_piece(r)
                        if x is not None:
                            try:self._publish(k,self._render(k,x))
                            except Exception:self._retry(k)
                publish_available()
                miss=[r for r in plan if get_piece(r) is None]
                if miss and not self.stopped.is_set():
                    try:
                        # Requiring two readings ON THE LEASED LAUNCH PATH below
                        # prevents preflight-load races with competing workers.
                        if memory_available()<6400:
                            guard_failed=True;guard_reason="ram_low_start";raise OSError('RAM startup guard')
                        if not self._gpu_idle():
                            guard_failed=True;guard_reason="gpu_busy";raise OSError('GPU startup guard')
                        manager=LocalHeavyLease(self.base/'LocalHeavyLeaseV1')
                        root=self.base/('QwenTTS' if engine=='qwen' else 'CosyVoice3')
                        parent=root/'progressive-jobs-v3'
                        exe=root/'.venv'/'Scripts'/'python.exe';worker=root/('qwen_progressive_worker_v3.py' if engine=='qwen' else 'cosy_progressive_worker_v3.py')
                        if use_local:worker=local_refs.worker_path()
                        deadline=int(time.time())+180
                        def launch(path):
                            nonlocal guard_failed,guard_reason
                            with self.cv:
                                aborted=studio_batch and all(k in self._studio_keys and k in self._studio_cancelled for k in keys)
                            if aborted:
                                guard_failed=True;guard_reason="playback_priority";raise OSError('studio preempted')
                            if self.stopped.is_set() or memory_available()<6400:
                                guard_failed=True;guard_reason="service_closing" if self.stopped.is_set() else "ram_low_start";raise OSError('RAM startup guard')
                            # Second read after the lease is held and before Popen.
                            if self.stopped.wait(.35) or memory_available()<6400:
                                guard_failed=True;guard_reason="service_closing" if self.stopped.is_set() else "ram_low_start";raise OSError('RAM startup guard')
                            with GPU_START_LOCK:
                                if not self._gpu_idle():
                                    guard_failed=True;guard_reason="gpu_busy";raise OSError('GPU startup guard')
                                args=[str(exe),'-B','-u',str(worker),'--plan',str(path),'--deadline',str(deadline)]
                                if engine=='qwen':args+=['--device','cuda','--batch',str(batch)]
                                env=dict(os.environ,HF_HUB_OFFLINE='1',TRANSFORMERS_OFFLINE='1',HF_HUB_DISABLE_TELEMETRY='1',PYTHONIOENCODING='utf8',PYTHONDONTWRITEBYTECODE='1')
                                proc=subprocess.Popen(args,cwd=root,env=env,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,
                                                        creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
                                with self.cv:self._active=(engine,proc);self.metrics[engine]['launches']+=1
                                return proc
                        # The established supervisor only stops the concrete owned
                        # child and preserves the lease if exit is unconfirmed.
                        def cancelled():
                            nonlocal guard_failed,guard_reason
                            with self.cv:
                                abort_studio=studio_batch and all(k in self._studio_keys and k in self._studio_cancelled for k in keys)
                            if abort_studio:
                                guard_failed=True;guard_reason="playback_priority";return True
                            if self.stopped.is_set() or memory_available()<2200:
                                guard_failed=True;guard_reason="service_closing" if self.stopped.is_set() else "ram_low_runtime"
                                return True
                            return False
                        run_leased_supervised(miss,cache,parent,launch,manager,engine,deadline,
                          on_ready=lambda _keys: publish_available(),
                          cancelled=cancelled,
                          memory_available=memory_available,poll_interval=.15,timeout=180)
                    except Exception as exc:
                        if type(exc).__name__ in ('LeaseBusy','LeaseExitUnconfirmed'):
                            guard_failed=True;guard_reason='lease_busy'
                        if type(exc).__name__=='LeaseExitUnconfirmed' and getattr(exc,'session',None):
                            with self.cv:self._unconfirmed=(exc.session,getattr(exc,'proc',None))
                    finally:
                        with self.cv:
                            if self._active and self._active[1].poll() is not None:self._active=None
                    publish_available()
            except Exception:
                pass
            finally:
                all_ready=True
                with self.cv:self.metrics[engine]['lastMs']=round((time.monotonic()-started)*1000)
                for k in keys:
                    with self.cv:
                        made=k in self.ready;self.inflight.discard(k);self._studio_keys.discard(k);self._studio_cancelled.discard(k)
                        if not made:
                            all_ready=False;self.metrics[engine]['deferred' if guard_failed else 'failed']+=1
                    if not made:self._retry(k)
                with self.cv:
                    self.metrics[engine]['lastOutcome']='ready' if all_ready else 'deferred' if guard_failed else 'failed'
                    self.metrics[engine]['lastReason']=None if all_ready else guard_reason or 'synthesis_failed'
