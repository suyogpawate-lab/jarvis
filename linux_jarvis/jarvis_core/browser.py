"""Launch Obscura interactively; this is not an automation/CDP adapter."""
import shutil, subprocess
from .config import Config

def open_obscura(url: str, cfg: Config | None = None) -> subprocess.Popen:
    from urllib.parse import urlparse
    parsed=urlparse(url)
    if parsed.scheme not in {"http","https"} or not parsed.netloc:
        raise ValueError("Only absolute http(s) URLs are accepted")
    cfg=cfg or Config.from_env()
    binary=shutil.which(cfg.browser_bin)
    if not binary: raise FileNotFoundError(f"Browser not installed: {cfg.browser_bin}")
    return subprocess.Popen([binary,url],close_fds=True)
