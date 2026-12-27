from dataclasses import dataclass
import os
from pathlib import Path

@dataclass(frozen=True)
class Config:
    home: Path
    db_path: Path
    audit_path: Path
    ollama_url: str
    orchestrator_model: str
    coder_model: str
    model_timeout: int
    min_needle_confidence: float
    allow_omniroute: bool
    omniroute_base_url: str
    omniroute_model: str
    omniroute_api_key: str
    browser_bin: str

    @classmethod
    def from_env(cls):
        home = Path(os.getenv("JARVIS_HOME", str(Path.home()/".local/share/jarvis"))).expanduser()
        return cls(home, Path(os.getenv("JARVIS_DB", str(home/"memory.sqlite3"))).expanduser(),
            Path(os.getenv("JARVIS_AUDIT", str(home/"audit.jsonl"))).expanduser(),
            os.getenv("OLLAMA_URL","http://127.0.0.1:11434").rstrip("/"),
            os.getenv("JARVIS_ORCHESTRATOR_MODEL","qwen3:0.6b"),
            os.getenv("JARVIS_CODER_MODEL","qwen2.5-coder:0.5b"),
            max(5,int(os.getenv("JARVIS_MODEL_TIMEOUT","90"))),
            float(os.getenv("JARVIS_MIN_NEEDLE_CONFIDENCE","0.25")),
            os.getenv("JARVIS_ALLOW_OMNIROUTE","0").lower() in {"1","true","yes"},
            os.getenv("OMNIROUTE_BASE_URL","http://127.0.0.1:20128/v1").rstrip("/"),
            os.getenv("OMNIROUTE_MODEL","auto"), os.getenv("OMNIROUTE_API_KEY",""),
            os.getenv("JARVIS_BROWSER_BIN","obscura"))
