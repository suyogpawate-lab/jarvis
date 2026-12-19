"""Bootstrap and route JARVIS speech through the ZIP's persistent Sherpa server."""
from __future__ import annotations

import os
import signal
import socket
import subprocess
import sys
import threading
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
VOICE_ROOT = Path.home() / "jarvis_voice"
SERVER = ROOT / "jarvis.py"
LEGACY_SERVER = ROOT / "voice" / "jarvis_voice" / "server.py"
PREFIX = Path(os.environ.get("PREFIX", "/data/data/com.termux/files/usr"))
SOCKET_FILE = PREFIX / "tmp" / "jarvis_tts_v2.sock"
LEGACY_SOCKET_FILE = PREFIX / "tmp" / "jarvis_tts.sock"
_server_process = None
_ensure_lock = threading.Lock()


def _link(source: Path, target: Path) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.is_symlink() and target.resolve() == source.resolve():
        return
    if target.exists() and not target.is_symlink():
        return
    if target.is_symlink():
        target.unlink()
    target.symlink_to(source, target_is_directory=source.is_dir())


def prepare_layout() -> None:
    """Map project-local model assets to the paths expected by the ZIP scripts."""
    models = {
        "alan": ("en_GB-alan-medium", "en_GB-alan-medium.onnx"),
        "bryce": ("en_US-bryce-medium", "en_US-bryce-medium.onnx"),
    }
    espeak_candidates = [
        Path(os.environ.get("JARVIS_ESPEAK_DATA", "")).expanduser()
        if os.environ.get("JARVIS_ESPEAK_DATA") else Path("/nonexistent"),
        ROOT / "voice" / "data" / "espeak-ng-data",
        PREFIX / "share" / "espeak-ng-data",
    ]
    espeak = next((p for p in espeak_candidates if p.is_dir() and any(p.iterdir())), None)
    VOICE_ROOT.mkdir(parents=True, exist_ok=True)
    for voice, (model_name, model_file) in models.items():
        source = ROOT / "models" / "sherpa" / voice
        target = VOICE_ROOT / ("vits-piper-" + model_name)
        target.mkdir(parents=True, exist_ok=True)
        for filename in (model_file, "tokens.txt"):
            src = source / filename
            if not src.is_file():
                raise FileNotFoundError(
                    f"Missing Sherpa voice asset: {src}. "
                    "Run python scripts/prepare_sherpa_assets.py"
                )
            _link(src, target / filename)
        if espeak is None:
            raise FileNotFoundError(
                "eSpeak NG data is missing. Install it with: pkg install espeak-ng"
            )
        _link(espeak, target / "espeak-ng-data")
    (VOICE_ROOT / "fx").mkdir(parents=True, exist_ok=True)


def server_running() -> bool:
    if not SOCKET_FILE.exists():
        return False
    try:
        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as client:
            client.settimeout(1.0)
            client.connect(str(SOCKET_FILE))
            client.shutdown(socket.SHUT_WR)
            return client.recv(16) == b"OK"
    except OSError:
        return False


def _stop_legacy_server() -> None:
    """Stop only an older JARVIS ZIP voice server before starting protocol v2."""
    target = os.fsencode(str(LEGACY_SERVER))
    proc_root = Path("/proc")
    for entry in proc_root.iterdir():
        if not entry.name.isdigit():
            continue
        pid = int(entry.name)
        if pid == os.getpid():
            continue
        try:
            command = (entry / "cmdline").read_bytes()
        except OSError:
            continue
        if target not in command:
            continue
        try:
            os.kill(pid, signal.SIGTERM)
        except ProcessLookupError:
            continue
        except PermissionError:
            raise RuntimeError(f"Cannot stop legacy JARVIS ZIP voice server PID {pid}.")
        deadline = time.monotonic() + 1.5
        while (proc_root / str(pid)).exists() and time.monotonic() < deadline:
            time.sleep(0.05)
        if (proc_root / str(pid)).exists():
            try:
                os.kill(pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
    try:
        LEGACY_SOCKET_FILE.unlink(missing_ok=True)
    except OSError:
        pass


def ensure_server(timeout: float = 30.0) -> bool:
    """Start or reuse the v2 ZIP server, serializing concurrent startup attempts."""
    with _ensure_lock:
        return _ensure_server_locked(timeout)


def _ensure_server_locked(timeout: float = 30.0) -> bool:
    global _server_process
    if server_running():
        return True
    _stop_legacy_server()
    prepare_layout()
    cache = Path(os.environ.get("XDG_CACHE_HOME", str(Path.home() / ".cache"))) / "jarvis"
    cache.mkdir(parents=True, exist_ok=True)
    log_path = cache / "zip_voice_server.log"
    log = log_path.open("a", encoding="utf-8")
    _server_process = subprocess.Popen(
        [sys.executable, str(SERVER), "--embedded-module", "voice.jarvis_voice.server"],
        cwd=str(ROOT),
        stdin=subprocess.DEVNULL,
        stdout=log,
        stderr=log,
        start_new_session=True,
        close_fds=True,
    )
    log.close()

    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if server_running():
            return True
        if _server_process.poll() is not None:
            try:
                details = log_path.read_text(encoding="utf-8", errors="replace")[-5000:]
            except OSError:
                details = "Unable to read the ZIP voice server log."
            raise RuntimeError(
                f"ZIP voice server exited with code {_server_process.returncode}. "
                f"Log: {log_path}\n{details}"
            )
        time.sleep(0.25)
    raise RuntimeError(
        f"ZIP voice server did not open its socket within {timeout:.0f}s. "
        f"Log: {log_path}"
    )


def interrupt() -> bool:
    """Ask the persistent ZIP voice server to stop playback and invalidate synthesis."""
    if not server_running():
        return False
    try:
        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as client:
            client.settimeout(1.5)
            client.connect(str(SOCKET_FILE))
            client.sendall(b"INTERRUPT")
            client.shutdown(socket.SHUT_WR)
            response = client.recv(64)
            return response == b"OK"
    except OSError:
        return False


def speak(text: str, voice: str | None = None) -> bool:
    text = str(text or "").strip()
    if not text:
        return False
    if not server_running():
        ensure_server()
    selected = (voice or os.environ.get("JARVIS_SHERPA_VOICE", "alan")).strip().lower()
    if selected not in ("alan", "bryce"):
        selected = "alan"
    payload = f"{selected}:::{text}".encode("utf-8")
    try:
        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as client:
            client.settimeout(240)
            client.connect(str(SOCKET_FILE))
            client.sendall(payload)
            client.shutdown(socket.SHUT_WR)
            response = bytearray()
            while True:
                chunk = client.recv(4096)
                if not chunk:
                    break
                response.extend(chunk)
    except OSError as exc:
        raise RuntimeError(f"ZIP voice socket request failed: {exc}") from exc

    result = response.decode("utf-8", errors="replace").strip()
    if result != "OK":
        raise RuntimeError(result or "ZIP voice server closed without a response.")
    return True
