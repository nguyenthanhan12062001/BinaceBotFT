import json, os, tempfile

class StateManager:
    def __init__(self, path, schema_version=1):
        self.path, self.schema_version = path, schema_version
    def load(self):
        if not os.path.exists(self.path): return {"schema_version": self.schema_version}
        with open(self.path, encoding="utf-8") as f: state = json.load(f)
        if not isinstance(state, dict): raise RuntimeError("State root must be object")
        version = state.get("schema_version", 0)
        if version > self.schema_version: raise RuntimeError("State schema newer than this bot")
        state["schema_version"] = self.schema_version
        return state
    def save(self, state):
        directory = os.path.dirname(os.path.abspath(self.path))
        fd, temp = tempfile.mkstemp(prefix=".v7-state-", dir=directory, text=True)
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                json.dump(state, f, ensure_ascii=False, indent=2)
                f.flush(); os.fsync(f.fileno())
            os.replace(temp, self.path)
        except Exception:
            try: os.unlink(temp)
            except OSError: pass
            raise
