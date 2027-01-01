"""Serialize GPU startups inside the bridge; only the owning worker releases its reservation."""
import threading
GPU_START_LOCK = threading.Lock()
BREEZE_RESERVED = threading.Event()
