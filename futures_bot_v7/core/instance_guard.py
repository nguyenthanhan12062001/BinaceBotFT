import os

class InstanceGuard:
    """Exclusive process lock using atomic file creation; stale locks fail closed."""
    def __init__(self, path): self.path, self.fd = path, None
    def acquire(self):
        try: self.fd = os.open(self.path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        except FileExistsError as exc: raise RuntimeError("Another V7 instance may be running; inspect lock file") from exc
        os.write(self.fd, str(os.getpid()).encode())
        return self
    def release(self):
        if self.fd is not None:
            os.close(self.fd); self.fd = None
            try: os.unlink(self.path)
            except FileNotFoundError: pass
    def __enter__(self): return self.acquire()
    def __exit__(self, *_): self.release()
