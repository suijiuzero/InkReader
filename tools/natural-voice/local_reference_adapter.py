"""Optional local voice provider boundary.

The public service publishes a generic authenticated catalogue/playback
protocol. It does not bundle private speaker registrations, references, model
weights, proofs, local synthesis workers or per-user audio transforms.
An owner-installed provider in the ignored runtime or explicitly configured
local directory may supply this API. No network request can install a
provider or specify any path.
"""
from pathlib import Path
import importlib.util,sys,stat
from runtime_config import RUNTIME,private_provider_dir

def _load(name,folder):
    path=folder/(name+'.py')
    try:
        st=path.lstat()
        if path.is_symlink() or not stat.S_ISREG(st.st_mode) or getattr(st,'st_file_attributes',0)&0x400:
            return None
        # A private provider must not shadow an unrelated same-name local module.
        name="_inkreader_provider_"+name
        spec=importlib.util.spec_from_file_location(name,path)
        if spec is None or spec.loader is None:return None
        m=importlib.util.module_from_spec(spec);sys.modules[name]=m
        try:spec.loader.exec_module(m)
        except Exception:
            sys.modules.pop(name,None);return None
        return m
    except OSError:return None

_FOLDER=private_provider_dir()
_PROVIDER=_load('local_cosy_refs',_FOLDER)
def _load_adjustment():
    if _PROVIDER is None:
        return None
    # Existing provider extensions import their sibling by its legacy name.
    prior = sys.modules.get("local_cosy_refs")
    try:
        sys.modules["local_cosy_refs"] = _PROVIDER
        return _load("local_voice_loudness", _FOLDER)
    finally:
        if prior is None:
            sys.modules.pop("local_cosy_refs", None)
        else:
            sys.modules["local_cosy_refs"] = prior

_ADJUSTMENT = _load_adjustment()
ROOT=Path(getattr(_PROVIDER,'ROOT',RUNTIME/'local-reference-voices'))

def candidate_gender(voice_id):
    if _PROVIDER is None:return None
    try:
        value=_PROVIDER.candidate_gender(voice_id)
        return value if value in ('male','female') else None
    except (ValueError,TypeError,AttributeError):return None

def is_local_voice(voice_id):
    """Recognition is distinct from a gender routing label: a locally
    authorized narrator-only/studio voice may have no mobile gender role."""
    if _PROVIDER is None:return False
    try:
        fn=getattr(_PROVIDER,'is_local_voice',None)
        return bool(fn(voice_id)) if fn is not None else candidate_gender(voice_id) is not None
    except (OSError,ValueError,TypeError,AttributeError):return False

def runtime_signature(registry):
    if _PROVIDER is None:raise ValueError('optional local reference provider not installed')
    return _PROVIDER.runtime_signature(registry)

def load_entries(signature=None):
    if _PROVIDER is None:return {}
    try:
        rows=_PROVIDER.load_entries(signature=signature)
        return rows if isinstance(rows,dict) else {}
    except (OSError,ValueError,TypeError,AttributeError):return {}

def recipe(entry,signature):
    if _PROVIDER is None:raise ValueError('optional local reference provider not installed')
    return _PROVIDER.recipe(entry,signature)

def with_gain(entries):
    if _ADJUSTMENT is None:return entries
    return _ADJUSTMENT.with_gain(entries)

def boost_wave(raw,gain):
    if gain==1000:return raw
    if _ADJUSTMENT is None:raise ValueError('local output adjustment not installed')
    return _ADJUSTMENT.boost_wave(raw,gain)

def worker_path():
    if _PROVIDER is None:raise ValueError('optional local reference provider not installed')
    path=_FOLDER/'local_cosy_worker.py'
    st=path.lstat()
    if path.is_symlink() or not stat.S_ISREG(st.st_mode) or getattr(st,'st_file_attributes',0)&0x400:
        raise ValueError('invalid local provider worker')
    return path
