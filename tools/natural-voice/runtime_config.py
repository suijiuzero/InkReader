"""Optional user-installed local voice/evidence runtime locations.
The deployment configuration is deliberately local and is never distributed.
"""
from pathlib import Path
import json,os,stat
ROOT=Path(__file__).resolve().parent
RUNTIME=ROOT/'.runtime'

def read_local_json(name,limit=128*1024):
    if Path(name).name!=name or not name.endswith('.json'):raise ValueError('invalid local configuration name')
    p=RUNTIME/name;s=p.lstat()
    if not stat.S_ISREG(s.st_mode) or p.is_symlink() or s.st_nlink!=1 or not 0<s.st_size<=limit or getattr(s,'st_file_attributes',0)&0x400:
        raise ValueError('unsafe local configuration')
    data=p.read_bytes()
    if len(data)!=s.st_size:raise ValueError('configuration changed')
    value=json.loads(data.decode('utf-8-sig'))
    if not isinstance(value,dict):raise ValueError('invalid local configuration')
    return value

def optional_config():
    try:return read_local_json('optional-runtime.json')
    except (OSError,ValueError,TypeError):return {}

def directory(key,env=None,default=None):
    explicit=os.environ.get(env) if env else None
    raw=explicit or optional_config().get(key)
    if isinstance(raw,str) and raw.strip():
        p=Path(raw).expanduser()
        if p.is_absolute():return p.resolve()
    return Path(default).resolve() if default is not None else None

def neural_root():
    return directory('neural_root','INKREADER_NEURAL_ROOT',RUNTIME/'neural-runtime')

def evidence_root():
    return directory('evidence_root','INKREADER_EVIDENCE_DIR',RUNTIME/'evidence-runtime')

def private_provider_dir():
    return directory('private_provider_dir','INKREADER_PRIVATE_PROVIDER_DIR',RUNTIME/'private-provider')
