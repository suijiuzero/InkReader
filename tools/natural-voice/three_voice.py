"""Bounded Chinese dialogue routing; output always partitions the supplied spoken text.
No identity/model guesses, learning from user text, remote service or stored chapter."""
from __future__ import annotations
import re
import io
import wave
import array
from local_evidence import LocalEvidence
from speech_subject import candidates as subject_candidates, blocks_inheritance, fictional_title_evidence
EVIDENCE=LocalEvidence()
DIALOGUE_RULES_VERSION=2

OPEN = {"“":"”","「":"」","『":"』","‘":"’",'"':'"'}
CLOSE = set(OPEN.values())
F = "她|女人|女孩|女士|女孩子|姑娘|老太太|母亲|妈妈|奶奶|姐姐|妹妹|阿姨|妻子|女儿|女声|女医生|女警|女老师"
M = "他|男人|男孩|先生|男孩子|小伙子|老爷爷|父亲|爸爸|爷爷|哥哥|弟弟|叔叔|丈夫|儿子|男声|男医生|男警|男老师"
TAG = r"(?:低声|轻声|悄声|轻轻|小声|缓缓|慢慢|大声|压低声音|提高声音|忽然|突然|又|便|忙|接着|笑着|冷冷地|平静地|叹了口气，)?"
VERB = r"(?:答道|问道|说道|喊道|说完|回答|开口|反问|追问|提醒|嚷道|笑道|叫道|嘀咕|应道|补充道|说|问|答|喊|道)"
ACT = r"(?:点了点头|摇了摇头|放下杯子|抬起头|站起身|皱了皱眉|叹了口气)"
SUB = rf"(?P<actor>{F}|{M})"
QUAL = r"(?:一个|一位|那个|那位|这个|这位|门口的|旁边的|对面的|身后的)?"
PRE = re.compile(r"(?:^|[。！？；，,\n：:]\s*)"+QUAL+SUB+r"(?:对(?:她|他|我|大家|众人))?"+TAG+"(?:"+VERB+"|"+ACT+r")[了道]?\s*[：:，,]?\s*$")
POST = re.compile(r"^\s*[，,]?\s*"+QUAL+SUB+TAG+VERB+r"(?=$|[\s，。！？：:；,!?])")
RISK = re.compile(r"录音|录影|录制|播放|广播|喇叭|扬声器|屏幕|留言|短信|纸上|纸条|信上|信里|信中|信笺|写道|写着|写下|刻着|碑文|牌面|碑上|字幕|记得|记起|回想|回忆|想起|梦里|梦中|心里|心想|默念|暗想|暗自想|默想|心头想|心声|心底|脑海|想道|内心|想象|曾经|当年|那时|当时|台词|排练|剧本|舞台|彩排|台本|演戏|扮演|模仿|背诵|念道|朗读|转述|据说|假装|如果|假如|并没|并未|没有说|不曾|没说")
def gender(actor):
    return "female" if actor in F.split("|") else "male"

def route_detail(left, right, backed=()):
    """Return voice and provenance; default fictional roles are not factual gender."""
    context=left[-180:]
    tail=re.split(r'[。！？；\n]',right[:100],maxsplit=1)[0]
    if RISK.search(context) or RISK.search(tail):return "narrator","non_current_source"
    if blocks_inheritance(left,right):return "narrator","unknown_reporting_subject"
    a,b=PRE.search(left[-100:]),POST.search(right[:68])
    left_title,left_heuristic=fictional_title_evidence(left,"")
    right_title,right_heuristic=fictional_title_evidence("",right)
    left_explicit=left_title|subject_candidates(left,"")|({gender(a["actor"])} if a else set())
    right_explicit=right_title|subject_candidates("",right)|({gender(b["actor"])} if b else set())
    # "猪妖说道：…女店主回答" has two separate reporting subjects.
    # Do not use the default heuristic to settle that attribution; a direct
    # pronoun such as 她 can instead provide the explicit local gender clue.
    if (left_heuristic and right_explicit and (right_title or not b or b["actor"] not in ("他","她"))) or (
            right_heuristic and left_explicit and (left_title or not a or a["actor"] not in ("他","她"))):
        return "narrator","conflicting_reporting_subjects"
    verified=left_explicit|right_explicit|{g for g in backed if g in ("male","female")}
    if len(verified)>1:return "narrator","conflicting_evidence"
    if len(verified)==1:return next(iter(verified)),"explicit_or_context"
    if left_heuristic or right_heuristic:return "male","heuristic_fictional_title"
    return "narrator","unknown"


def route(left,right):
    return route_detail(left,right)[0]

def plan(text, before="", after="", infer=None):
    """(voice, exact text) spans; incomplete/nested quotations use narration."""
    s=before+text+after; lo,hi=len(before),len(before)+len(text)
    matches=[]; stack=[]; nested=False
    for i,c in enumerate(s):
        if stack and c==stack[-1][0]:
            _,a=stack.pop()
            if not stack: matches.append((a,i+1,not nested))
        elif c in OPEN:
            if not stack:nested=False
            else:nested=True
            stack.append((OPEN[c],i))
        elif c in CLOSE:
            if stack:nested=True
    out=[]
    def add(v,a,z):
        a=max(a,lo);z=min(z,hi)
        if a>=z:return
        if out and out[-1][0]==v:out[-1]=(v,out[-1][1]+s[a:z])
        else:out.append((v,s[a:z]))
    pos=0
    for j,(a,z,simple) in enumerate(matches):
        if a>=hi:break
        if z<=lo:pos=z;continue
        # With 384 neighbors either side, complete quotes <=224 have the same
        # 144-left/96-right evidence at any sentence cut, seek or prefetch.
        simple=simple and z-a<=224
        add("narrator",pos,a)
        # Avoid stealing a following quote's preposed attribution as the
        # previous quote's postposed attribution.
        nexta=matches[j+1][0] if j+1<len(matches) else len(s)
        left=s[max(pos,a-180):a]
        right=s[z:min(z+100,nexta)]
        if nexta<len(s) and right.rstrip().endswith(("：",":")):right=""
        backed=set()
        if simple and infer and not RISK.search(left) and not RISK.search(re.split(r'[。！？；\n]',right[:100],maxsplit=1)[0]):
            x=max(0,a-144); y=min(len(s),z+96)
            evidence=[(x+i,x+j,g) for i,j,g in infer(s[x:y])]
            backed={g for x,y,g in evidence if x<=a+1 and y>=z-1}
        v=route_detail(left,right,backed)[0] if simple else "narrator"
        add(v,a,z);pos=z
    add("narrator",pos,len(s))
    assert "".join(piece for _,piece in out)==text
    return out

def requested_engine(role, narrator_preset, cast_preset):
    if role=="narrator":return narrator_preset
    if cast_preset=="mixed":return "qwen" if role=="male" else "cosy"
    return cast_preset

def split_neural_parts(parts,narrator_preset,cast_preset):
    """Bound each neural piece independently, preserving role and all text.
    Existing <=cap cache recipes do not change. Prefer strong punctuation
    near the cap; a long unpunctuated passage has a deterministic hard cut.
    """
    out=[]
    for role,text in parts:
        engine=requested_engine(role,narrator_preset,cast_preset)
        cap=125 if engine=="qwen" else 160 if engine=="cosy" else None
        if cap is None or len(text)<=cap:
            out.append((role,text));continue
        while len(text)>cap:
            floor=max(1,cap//2)
            strong=[i+1 for i,c in enumerate(text[:cap]) if i+1>=floor and c in "。！？；!?;\n"]
            weak=[i+1 for i,c in enumerate(text[:cap]) if i+1>=floor and c in "，、：,:"]
            cut=(strong or weak or [cap])[-1]
            out.append((role,text[:cut]))
            text=text[cut:]
        if text:out.append((role,text))
    assert "".join(t for _,t in out)=="".join(t for _,t in parts)
    return out

def _collect_parts(parts,narrator_preset,cast_preset,palette,rate,pitch,ready_only=False,voice_choices=None):
    # Resolve all roles before emitting audio. Never half-replay a sentence.
    hits={};states=[]
    for i,(role,piece) in enumerate(parts):
        engine=requested_engine(role,narrator_preset,cast_preset)
        if engine=="system" or not any(c.isalnum() for c in piece):continue
        voice=(voice_choices or {}).get(engine,{}).get(role)
        select={"voice_id":voice} if voice is not None else {}
        try:
            sampler=getattr(palette,"lookup_piece",None) if ready_only else getattr(palette,"try_piece",None)
            value=sampler(role,engine,piece,rate,pitch,**select) if sampler else None
            if value is not None:
                hits[i]=value;continue
            state=getattr(palette,"piece_status",None)
            status,retry=state(role,engine,piece,rate,pitch,**select) if state else ("queued" if not ready_only else "deferred",1000)
            # A completion between the callbacks may become ready. Only mark
            # ready when we really got bytes; don't advertise an empty hit.
            if status=="ready":
                late=getattr(palette,"lookup_piece",None)
                value=late(role,engine,piece,rate,pitch,**select) if late else None
                if value is not None:hits[i]=value;continue
                status,retry="deferred",1000
        except (RuntimeError,OSError,ValueError):
            status,retry="unavailable",0
        if status not in ("queued","running","deferred","unavailable"):
            status,retry="unavailable",0
        states.append((status,retry))
    if not states:return hits,"ready",0
    # Failure or deferred pieces must not look fully prepared merely because
    # another fragment is running. Retry is advisory, bounded, and no source
    # identifiers are ever exposed.
    for state in ("unavailable","deferred","running","queued"):
        rs=[r for s,r in states if s==state]
        if rs:return hits,state,min(15000,max(0,max(rs)))
    return hits,"unavailable",0

def obtain_pieces(parts,narrator_preset,cast_preset,palette,rate,pitch):
    hits,status,_=_collect_parts(parts,narrator_preset,cast_preset,palette,rate,pitch)
    return hits,status!="ready"

def prewarm_status(text,before,after,rate,pitch,narrator_preset,cast_preset,palette,voice_choices=None):
    parts=split_neural_parts(plan(text,before,after,EVIDENCE.infer),narrator_preset,cast_preset)
    if len(parts)>24:return dict(ready=False,eligible=False,status="ineligible",retryAfterMs=0)
    _,status,retry=_collect_parts(parts,narrator_preset,cast_preset,palette,rate,pitch,voice_choices=voice_choices)
    return dict(ready=status=="ready",eligible=True,status=status,retryAfterMs=retry)

def prewarm(text,before,after,rate,pitch,narrator_preset,cast_preset,palette,voice_choices=None):
    return prewarm_status(text,before,after,rate,pitch,narrator_preset,cast_preset,palette,voice_choices)["ready"]

def synthesize(worker, text, before, after, rate, pitch, language, narrator, normal,
               narrator_preset="system", cast_preset="system", palette=None,
               ready_only=False, report=None,voice_choices=None):
    def note(mode,status):
        if report is not None:report.update(mode=mode,status=status)
    parts=split_neural_parts(plan(text,before,after,EVIDENCE.infer),narrator_preset,cast_preset)
    if len(parts)>24:
        note("fallback","ineligible")
        return normal(text)
    hits,status,_=_collect_parts(parts,narrator_preset,cast_preset,palette,rate,pitch,ready_only,voice_choices)
    if status!="ready":
        note("fallback",status);return normal(text)
    if not hits and all(v=="narrator" for v,_ in parts):
        note("system","ready");return normal(text)
    note("neural" if hits else "system","ready")
    chunks=[]; params=None; size=0
    for i,(v,t) in enumerate(parts):
        if not any(c.isalnum() for c in t):continue  # punctuation alone is silent
        if i in hits:buf=hits[i]
        else:buf=normal(t) if v=="narrator" else worker.synthesize(t,rate,pitch,language,"three_"+v)
        with wave.open(io.BytesIO(buf),"rb") as w:
            spec=(w.getnchannels(),w.getsampwidth(),w.getframerate(),w.getcomptype())
            if spec[0:2]!=(1,2) or spec[3]!="NONE":
                note("fallback","unavailable");return normal(text)
            if params is None:params=spec
            data=w.readframes(w.getnframes())
            if spec[2]!=params[2]:
                # Mixed local 22.05 kHz and cloud 24 kHz; preserve duration and pitch.
                a=array.array("h");a.frombytes(data);count=round(len(a)*params[2]/spec[2])
                if not len(a) or not count:continue
                out=array.array("h");scale=spec[2]/params[2]
                for i in range(count):
                    pos=min(i*scale,len(a)-1);j=int(pos)
                    out.append(round(a[j]+(a[min(j+1,len(a)-1)]-a[j])*(pos-j)))
                data=out.tobytes()
            size+=len(data)
            if size>11_900_000:raise ValueError("audio too large")
            chunks.append(data)
    if not chunks:
        note("system","ready");return normal(text)
    out=io.BytesIO()
    with wave.open(out,"wb") as w:
        w.setparams((*params[:3],0,params[3],"not compressed"));w.writeframes(b"".join(chunks))
    if report is not None and not hits and any(role!="narrator" for role,_ in parts):report["source"]="pc_system_multivoice"
    return out.getvalue()
