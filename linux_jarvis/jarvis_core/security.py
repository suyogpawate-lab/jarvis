import hashlib, hmac, json, os, secrets, sys, time
from pathlib import Path

class AuditLog:
    """Append-only HMAC-chained log. Tampering is detected on the next write."""
    def __init__(self,path:Path):
        self.path=path; path.parent.mkdir(parents=True,exist_ok=True)
        self.key_path=path.with_suffix(path.suffix+".key")
        if not self.key_path.exists():
            fd=os.open(self.key_path,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600)
            with os.fdopen(fd,"wb") as f: f.write(secrets.token_bytes(32))
        os.chmod(self.key_path,0o600); self.key=self.key_path.read_bytes()
        if self.path.exists(): os.chmod(self.path,0o600)
    def _last_mac(self):
        last="0"*64
        if self.path.exists():
            for line in self.path.read_text(encoding="utf-8").splitlines():
                try:
                    rec=json.loads(line); mac=rec.pop("mac")
                    if rec.get("prev")!=last: raise RuntimeError("Audit chain link mismatch")
                    raw=json.dumps(rec,sort_keys=True,separators=(",",":")).encode()
                    expected=hmac.new(self.key,raw,hashlib.sha256).hexdigest()
                    if not hmac.compare_digest(mac,expected): raise RuntimeError("Audit HMAC verification failed")
                    last=mac
                except (ValueError,KeyError,TypeError) as exc:
                    raise RuntimeError("Audit log integrity error") from exc
        return last
    def write(self,event,details=None):
        rec={"ts":time.time(),"event":event,"details":details or {},"prev":self._last_mac()}
        raw=json.dumps(rec,sort_keys=True,separators=(",",":")).encode()
        rec["mac"]=hmac.new(self.key,raw,hashlib.sha256).hexdigest()
        fd=os.open(self.path,os.O_CREAT|os.O_APPEND|os.O_WRONLY,0o600)
        with os.fdopen(fd,"a",encoding="utf-8") as f:
            f.write(json.dumps(rec,sort_keys=True)+"\n"); f.flush(); os.fsync(f.fileno())

class ApprovalGate:
    def __init__(self,audit): self.audit=audit
    def confirm(self,action,summary):
        if not sys.stdin.isatty():
            self.audit.write("approval_denied_noninteractive",{"action":action}); return False
        print(f"\n[AEGIS approval required] {action}: {summary}")
        ok=input("Approve this one-time action? [y/N] ").strip().lower() in {"y","yes"}
        self.audit.write("approval_granted" if ok else "approval_denied",{"action":action})
        return ok
