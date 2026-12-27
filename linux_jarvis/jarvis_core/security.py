import getpass, hashlib, hmac, json, os, secrets, sys, time
from pathlib import Path

class AuditLog:
    """Append-only HMAC chained log; key and file are user-private."""
    def __init__(self, path: Path):
        self.path=path; path.parent.mkdir(parents=True,exist_ok=True)
        self.key_path=path.with_suffix(path.suffix+".key")
        if not self.key_path.exists():
            fd=os.open(self.key_path,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600)
            with os.fdopen(fd,"wb") as f: f.write(secrets.token_bytes(32))
        os.chmod(self.key_path,0o600); self.key=self.key_path.read_bytes()
    def _last_mac(self):
        last="0"*64
        if self.path.exists():
            for line in self.path.read_text(encoding="utf-8").splitlines():
                try: last=json.loads(line)["mac"]
                except (ValueError,KeyError): raise RuntimeError("Audit integrity error")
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
