"""Starts JARVIS's helper services in the background when JARVIS starts.

Called from jarvis.init_services(), which both jarvis.py (terminal) and
jarvis_ui.py (terminal UI + web UI) run, so either way starts everything.

  OmniRoute       omniroute_daemon.sh        port 20128
  Knowledge Hub   knowledge_hub/app.py       port 8766
  WhatsApp bridge is started by ensure_whatsapp_daemon() in jarvis.py (unchanged).

Each service is checked first, so nothing is started twice. They run detached
(nohup + new session), so they keep running after JARVIS exits.
Set JARVIS_AUTOSTART_SERVICES=0 to turn all of this off.
"""

import os
import shutil
import socket
import subprocess
import sys
import threading
import time
from pathlib import Path

import requests

ROOT = Path(__file__).resolve().parent
LOG_DIR = ROOT / "data"

_started = False
_lock = threading.Lock()


def _say(text):
    """Write service lifecycle details to a log, never over the live CLI prompt."""
    LOG_DIR.mkdir(parents=True, exist_ok=True)
    with _lock:
        with (LOG_DIR / "services.log").open("a", encoding="utf-8") as log:
            log.write(f"[SERVICES] {text}\n")


def _port_open(port, timeout=0.5):
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=timeout):
            return True
    except OSError:
        return False


def _wait_for(check, seconds):
    deadline = time.time() + seconds
    while time.time() < deadline:
        try:
            if check():
                return True
        except Exception:
            pass
        time.sleep(0.5)
    return False


def _detached(cmd, cwd, log_name):
    """Start cmd fully detached from this process and terminal."""
    LOG_DIR.mkdir(parents=True, exist_ok=True)
    if shutil.which("nohup"):
        cmd = ["nohup"] + list(cmd)
    with open(LOG_DIR / log_name, "a", encoding="utf-8") as log:
        return subprocess.Popen(
            cmd,
            cwd=str(cwd),
            stdin=subprocess.DEVNULL,
            stdout=log,
            stderr=log,
            start_new_session=True,
        )


def _ensure_omniroute():
    if _port_open(20128):
        return _say("OmniRoute already running.")

    binary = shutil.which("omniroute")
    if not binary:
        return _say("OmniRoute skipped: the 'omniroute' command is not installed.")

    pid_file = LOG_DIR / "omniroute.pid"
    try:
        pid = int(pid_file.read_text(encoding="utf-8").strip())
        os.kill(pid, 0)
        cmdline = Path("/proc") / str(pid) / "cmdline"
        if cmdline.is_file() and b"omniroute" in cmdline.read_bytes():
            return _say("OmniRoute already running (pid %s)." % pid)
    except (OSError, ValueError):
        pass

    try:
        proc = _detached([binary, "--no-open"], ROOT, "omniroute.log")
        pid_file.write_text(str(proc.pid), encoding="utf-8")
    except Exception as exc:
        return _say(f"OmniRoute failed to start: {exc}")

    if _wait_for(lambda: _port_open(20128), 30):
        _say("OmniRoute started (port 20128).")
    else:
        _say(f"OmniRoute did not come up. Log: {LOG_DIR / 'omniroute.log'}")


def _hub_healthy():
    return requests.get("http://127.0.0.1:8766/health", timeout=1.5).ok


def _ensure_knowledge_hub():
    if _port_open(8766):
        return _say("Knowledge Hub already running.")

    hub = ROOT / "knowledge_hub"
    runtime = ROOT / "jarvis.py"
    if not runtime.is_file():
        return _say("Knowledge Hub skipped: consolidated jarvis.py runtime not found.")

    try:
        proc = _detached(
            [sys.executable, str(runtime), "--embedded-module", "knowledge_hub.app"],
            ROOT, "knowledge_hub.log",
        )
        (LOG_DIR / "knowledge_hub.pid").write_text(str(proc.pid))
    except Exception as exc:
        return _say(f"Knowledge Hub failed to start: {exc}")

    if _wait_for(_hub_healthy, 30):
        _say("Knowledge Hub started (port 8766).")
    else:
        _say(f"Knowledge Hub did not come up. Log: {LOG_DIR / 'knowledge_hub.log'}")


def _ensure_native_integrations_worker():
    """Start the optional detached, read-only provider sync worker once."""
    if os.getenv("JARVIS_NATIVE_INTEGRATIONS_WORKER", "1") == "0":
        return _say("Native integration worker disabled by configuration.")
    pid_file = LOG_DIR / "native_integrations_worker.pid"
    try:
        pid = int(pid_file.read_text().strip())
        os.kill(pid, 0)
        command = Path("/proc") / str(pid) / "cmdline"
        if command.is_file() and b"integrations.worker" in command.read_bytes():
            return _say("Native integration worker already running (pid %s)." % pid)
    except (OSError, ValueError):
        pass
    try:
        proc = _detached(
            [sys.executable, str(ROOT / "jarvis.py"), "--embedded-module", "integrations.worker"],
            ROOT, "native_integrations_worker.log",
        )
        pid_file.write_text(str(proc.pid), encoding="utf-8")
        _say("Native integration worker started (pid %s)." % proc.pid)
    except Exception as exc:
        _say("Native integration worker failed to start: %s" % exc)


def _run_all():
    workers = [
        threading.Thread(target=_ensure_omniroute, daemon=True),
        threading.Thread(target=_ensure_knowledge_hub, daemon=True),
        threading.Thread(target=_ensure_native_integrations_worker, daemon=True),
    ]
    for worker in workers:
        worker.start()
    for worker in workers:
        worker.join()


def start_background():
    """Non-blocking. Safe to call more than once."""
    global _started
    if os.getenv("JARVIS_AUTOSTART_SERVICES", "1") == "0":
        return
    with _lock:
        if _started:
            return
        _started = True
    threading.Thread(target=_run_all, daemon=True).start()

