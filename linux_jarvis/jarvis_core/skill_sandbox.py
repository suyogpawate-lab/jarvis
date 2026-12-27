"""Dry-run sandbox for candidate Python skills; never auto-installs or grants network."""
import shutil, subprocess, tempfile
from pathlib import Path

def dry_run_skill(source: str, timeout: int = 10) -> dict:
    bubblewrap=shutil.which("bwrap")
    if not bubblewrap: return {"passed":False,"reason":"bubblewrap is not installed"}
    with tempfile.TemporaryDirectory(prefix="jarvis-skill-") as tmp:
        root=Path(tmp); script=root/"candidate.py"; script.write_text(source,encoding="utf-8")
        cmd=[bubblewrap,"--unshare-all","--die-with-parent","--new-session",
             "--ro-bind","/usr","/usr","--ro-bind","/bin","/bin",
             "--ro-bind","/lib","/lib","--ro-bind","/lib64","/lib64",
             "--ro-bind",str(script),"/candidate.py","--proc","/proc","--dev","/dev",
             "--tmpfs","/tmp","--chdir","/tmp","/usr/bin/python3","-I","/candidate.py"]
        try:
            r=subprocess.run(cmd,capture_output=True,text=True,timeout=timeout,check=False)
            return {"passed":r.returncode==0,"returncode":r.returncode,
                    "stdout":r.stdout[-4000:],"stderr":r.stderr[-4000:],
                    "network":"unshared","filesystem":"read-only except isolated tmpfs"}
        except subprocess.TimeoutExpired:
            return {"passed":False,"reason":"timeout"}
