"""Loopback console tab lifecycle. No device, pairing or source data persisted."""
import re, secrets, threading, time

SESSION_ID=re.compile(r"[0-9a-f]{32}")
class ConsoleLifecycle:
    def __init__(self,shutdown,*,grace=10.,first_wait=30.,stale=180.,clock=time.monotonic):
        self.shutdown=shutdown;self.grace=grace;self.first_wait=first_wait;self.stale=stale;self.clock=clock
        self.lock=threading.RLock();self.finished=threading.Event()
        self.managed=False;self.sessions={};self.closed_tabs={};self.deadline=None;self.ending=False
        self.monitor=threading.Thread(target=self._monitor,daemon=True,name="inkreader-console-lifecycle")

    def start(self):self.monitor.start()
    def close(self):
        self.finished.set()
        if self.monitor.is_alive() and threading.current_thread() is not self.monitor:self.monitor.join(1)

    def snapshot(self):
        with self.lock:
            return {"managed":self.managed,"tabs":len(self.sessions),"closing":self.ending or bool(self.managed and self.deadline is not None and not self.sessions)}

    def claim(self):
        with self.lock:
            if self.ending:return False
            self.managed=True
            self.deadline=None if self.sessions else self.clock()+self.first_wait
            return True

    def pulse(self,sid):
        if not isinstance(sid,str) or not SESSION_ID.fullmatch(sid):return False
        with self.lock:
            if self.ending or self.closed_tabs.get(sid,0)>self.clock():return False
            if sid not in self.sessions and len(self.sessions)>=32:return False
            previous=self.sessions.get(sid)
            self.sessions[sid]={"seen":self.clock(),"watch":previous["watch"] if previous else None}
            # Actually opening the authenticated local console takes management;
            # a Quiet service remains resident until such a page opens.
            self.managed=True;self.deadline=None
            return True

    def open_watch(self,sid):
        if not self.pulse(sid):return None
        with self.lock:
            item=self.sessions.get(sid)
            if item is None or self.ending:return None
            generation=secrets.token_hex(8);item["watch"]=generation
            return generation

    def is_current(self,sid,generation):
        with self.lock:
            item=self.sessions.get(sid)
            return not self.ending and item is not None and item["watch"]==generation

    def leave(self,sid,generation=None):
        if not isinstance(sid,str) or not SESSION_ID.fullmatch(sid):return False
        with self.lock:
            item=self.sessions.get(sid)
            if item is None:return True # late duplicate leave is harmless
            if generation is not None and item["watch"]!=generation:return True
            self.sessions.pop(sid)
            if generation is None:
                self.closed_tabs[sid]=self.clock()+max(30.,self.grace*2)
                while len(self.closed_tabs)>64:self.closed_tabs.pop(next(iter(self.closed_tabs)))
            if self.managed and not self.sessions and not self.ending:self.deadline=self.clock()+self.grace
            return True

    def exit(self):
        with self.lock:
            if self.ending:return False
            self.ending=True;self.managed=True;self.deadline=self.clock()
        # Handler sends its response first then invokes exit; shutdown runs in
        # the independent monitor, never the serve_forever thread.
        return True

    def _tick(self):
        with self.lock:
            now=self.clock()
            for sid,t in tuple(self.closed_tabs.items()):
                if t<=now:self.closed_tabs.pop(sid,None)
            for sid,item in tuple(self.sessions.items()):
                # An authenticated open TCP watch outlives JS timer
                # throttling; only a session without it needs stale expiry.
                if item["watch"] is None and now-item["seen"]>self.stale:self.sessions.pop(sid)
            if self.managed and not self.sessions and self.deadline is None:self.deadline=now+self.grace
            if self.ending or self.managed and not self.sessions and self.deadline is not None and now>=self.deadline:
                self.ending=True;return True
            return False

    def _monitor(self):
        while not self.finished.wait(.25):
            if self._tick():
                self.shutdown();return
