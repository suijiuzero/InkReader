"""Known local model voice palette and previously synthesized original previews.
No cloning, user source text, downloads, or heavy inference during preview.
"""
from pathlib import Path
import hashlib,io,json,math,stat,wave
from local_reference_adapter import candidate_gender
from runtime_config import read_local_json

PROFILES={
 "qwen":(
  ("Serena","Serena","female","温柔柔和 · 普通话","Serena"),
  ("Vivian","Vivian","female","明亮年轻 · 普通话","Vivian"),
  ("Uncle_Fu","Uncle Fu","male","醇厚成熟 · 普通话","Uncle_Fu"),
  ("Dylan","Dylan","male","年轻北京口音","Dylan"),
  ("Eric","Eric","male","活泼成都口音","Eric"),
 ),
 "cosy":(
  ("a-neutral","A · 自然","female","偏高声线 · 自然","CosyVoice3 · A 自然"),
  ("a-calm","A · 舒缓","female","偏高声线 · 舒缓","CosyVoice3 · A 舒缓"),
  ("a-fast","A · 快节奏","female","偏高声线 · 快语速","CosyVoice3 · A 快语速"),
  ("b-neutral","B · 自然","male","偏低声线 · 自然","CosyVoice3 · B 自然"),
  ("b-calm","B · 沉稳","male","偏低声线 · 沉稳","CosyVoice3 · B 沉稳"),
 )}
DEFAULTS={"qwen":{"narrator":"Serena","male":"Uncle_Fu","female":"Vivian"},
          "cosy":{"narrator":"a-calm","male":"b-neutral","female":"a-neutral"}}
ROWS={e:{row[0]:row for row in rows} for e,rows in PROFILES.items()}

def normalize_choices(raw,allowed):
    if not isinstance(raw,dict) or len(raw)>2:raise ValueError("voice choices")
    normalized={}
    for engine,roles in raw.items():
        if engine not in allowed or engine not in ROWS or not isinstance(roles,dict) or len(roles)>3:
            raise ValueError("voice engine choices")
        checked={}
        for role,voice in roles.items():
            gender=ROWS[engine][voice][2] if isinstance(voice,str) and voice in ROWS[engine] else candidate_gender(voice) if engine=="cosy" else None
            if role not in ("narrator","male","female") or gender is None:
                raise ValueError("unknown voice choice")
            if role!="narrator" and gender!=role:raise ValueError("voice role mismatch")
            # A known but absent/unverified reference never yields neural PCM.
            # That old/stale selection will safely follow the existing system fallback.
            checked[role]=voice
        normalized[engine]=checked
    return normalized

def profile_rows(available_native,previews,local_entries=None):
    out={}
    for e,rows in PROFILES.items():
        present=[dict(id=i,label=label,gender=g,description=d,previewAvailable=(e,i) in previews)
                 for i,label,g,d,native in rows if native in available_native]
        if present and set(DEFAULTS[e].values())<=set(v["id"] for v in present):
            if e=="cosy" and local_entries:
                present.extend(v.profile for v in local_entries.values())
            out[e]=dict(voices=present,defaults=dict(DEFAULTS[e]))
    return out

# Audition filenames, text and verified hashes belong to the local
# installation, not the distributable application.
def _basename(value):
    if not isinstance(value,str) or not 1<=len(value)<=180 or Path(value).name!=value or value in ('.','..') or any(c in value for c in ('/','\\',':','\0')):
        raise ValueError("invalid local preview filename")
    return value

def _regular(path,max_bytes):
    st=path.lstat()
    if not stat.S_ISREG(st.st_mode) or st.st_nlink!=1 or st.st_size>max_bytes or st.st_size<1 or path.is_symlink() or getattr(st,'st_file_attributes',0)&getattr(stat,'FILE_ATTRIBUTE_REPARSE_POINT',0x400):
        raise ValueError("invalid preview artifact")
    raw=path.read_bytes()
    if len(raw)!=st.st_size:raise ValueError("changed preview")
    return raw

def _sha(raw):return hashlib.sha256(raw).hexdigest()

def _pcm_slice(raw,start=None,end=None):
    with wave.open(io.BytesIO(raw),"rb") as w:
        n=w.getnframes();hz=w.getframerate()
        if hz!=24000 or w.getnchannels()!=1 or w.getsampwidth()!=2 or w.getcomptype()!="NONE" or n<1 or n>hz*35:
            raise ValueError("preview audio format")
        a=0 if start is None else start;z=n if end is None else end
        if not 0<=a<z<=n or z-a>hz*16:raise ValueError("preview audio length")
        w.setpos(a);pcm=w.readframes(z-a)
        if len(pcm)!=2*(z-a):raise ValueError("truncated preview")
    f=io.BytesIO()
    with wave.open(f,"wb") as w:
        w.setparams((1,2,24000,0,"NONE","not compressed"));w.writeframes(pcm)
    return f.getvalue()

def load_previews(base,available,index=None):
    """Load only hash-verified original generated auditions from a locally
    installed manifest. Missing manifests or samples disable preview, not
    the base engine. Never substitute a reference or fetch an asset."""
    base=Path(base);answer={}
    try:index=read_local_json("verified-preview-index.json") if index is None else index
    except (OSError,ValueError,TypeError):return answer
    try:
        q=index["qwen"];stem=_basename(q["base_name"]);folder=base/"QwenTTS"/"audio"
        raw=_regular(folder/(stem+".wav"),3*1024*1024)
        meta=_regular(folder/(stem+".json"),16000)
        if _sha(raw)!=q["wav_sha256"] or _sha(meta)!=q["metadata_sha256"]:raise ValueError("Qwen original audition changed")
        rows=json.loads(meta.decode("utf8"))["segments"]
        for r in rows:
            voice=r["voice"]
            if voice not in ROWS["qwen"] or voice not in available or r["text"]!=q["text"]:continue
            a,z=round(r["start"]*24000),round(r["end"]*24000)
            answer["qwen",voice]=_pcm_slice(raw,a,z)
    except (OSError,KeyError,TypeError,ValueError,EOFError,wave.Error):pass
    try:
        c=index["cosy"];root=base/"CosyVoice3"
        verified=json.loads(_regular(root/"ENGINE_VERIFIED.json",32768))
        if verified.get("actual_wav_verified") is not True:raise ValueError("Cosy verification absent")
        for voice,record in c["voices"].items():
            if voice not in ROWS["cosy"] or ROWS["cosy"][voice][4] not in available:continue
            try:
                stem=_basename(record["stem"]);digest=record["sha256"]
                f=root/"audio"/(stem+"-cuda-fp16.wav")
                raw=_regular(f,2*1024*1024)
                meta=json.loads(_regular(f.with_suffix(".json"),32768))
                if _sha(raw)!=digest or verified["verified_file_hashes"][stem]!=digest or meta.get("text_sha256")!=c["text_sha256"]:
                    raise ValueError("Cosy original audition changed")
                answer["cosy",voice]=_pcm_slice(raw)
            except (OSError,KeyError,ValueError,TypeError,EOFError,wave.Error):pass
    except (OSError,ValueError,KeyError,TypeError,AttributeError):pass
    return answer
