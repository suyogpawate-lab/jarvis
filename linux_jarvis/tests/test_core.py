import json
import pytest
from jarvis_core.memory import MemoryStore
from jarvis_core.security import AuditLog

def test_memory_roundtrip(tmp_path):
    db=MemoryStore(tmp_path/"memory.db")
    saved=db.remember("Project uses Debian and SQLite","project")
    found=db.search("Debian SQLite")
    assert saved["stored"] and found[0]["id"]==saved["id"]
    assert db.delete(saved["id"]) and db.search("Debian SQLite")==[]
    db.close()

def test_audit_chain(tmp_path):
    path=tmp_path/"audit.jsonl"; audit=AuditLog(path); audit.write("test",{"ok":True})
    row=json.loads(path.read_text().splitlines()[0])
    assert row["event"]=="test" and len(row["mac"])==64
    assert (tmp_path/"audit.jsonl.key").stat().st_mode & 0o777==0o600

def test_audit_detects_tampering(tmp_path):
    path=tmp_path/"audit.jsonl"; audit=AuditLog(path); audit.write("original",{})
    path.write_text(path.read_text().replace("original","altered"))
    with pytest.raises(RuntimeError,match="HMAC"):
        audit.write("next",{})

def test_model_defaults(monkeypatch):
    monkeypatch.delenv("JARVIS_ORCHESTRATOR_MODEL",raising=False)
    monkeypatch.delenv("JARVIS_CODER_MODEL",raising=False)
    from jarvis_core.config import Config
    cfg=Config.from_env()
    assert cfg.orchestrator_model=="qwen3:0.6b"
    assert cfg.coder_model=="qwen2.5-coder:0.5b"
