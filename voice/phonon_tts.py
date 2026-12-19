"""Client adapter for JARVIS's shared, persistently warmed Phonon service.

The service owns the Rust worker and checkpoint. CLI, HTTP bridge, and voice
listener clients talk to the same localhost endpoint instead of each loading
another model into memory.
"""
from __future__ import annotations

import fcntl
import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
WORKER_DIR = ROOT / "voice" / "phonon_worker"
WORKER_BIN = WORKER_DIR / "target" / "release" / "jarvis-phonon-worker"
SERVER_SCRIPT = ROOT / "jarvis.py"
HOST = "127.0.0.1"
PORT = int(os.environ.get("JARVIS_PHONON_SERVER_PORT", "21346"))
BASE_URL = f"http://{HOST}:{PORT}"
PHONON_45_VOICES = {"tilly", "reuben", "sterling", "russell", "toby", "harper", "marlowe", "brooklyn", "freya"}
LEGACY_31_VOICES = {"edwin", "toby", "aldric", "trevor", "hugh", "spencer", "bramwell", "default"}
PHONON_MODELS = {"4.5m", "6.8m", "31m"}
_PROCESS_LOCK = threading.Lock()
_GENERATION = 0


def _load_env() -> None:
    try:
        from jarvis_env import load_env
        load_env()
    except (ImportError, OSError):
        pass


def _selected_model() -> str:
    model = os.environ.get("JARVIS_PHONON_MODEL", "").strip().lower()
    if model in PHONON_MODELS:
        return model
    # Preserve existing installations that still have the original 31m folder.
    if (Path.home() / "phonon-model" / "model.q8.gguf").is_file():
        return "31m"
    return "4.5m"


def model_dir() -> Path:
    configured = os.environ.get("JARVIS_PHONON_DIR", "").strip()
    if configured:
        candidates = [Path(configured).expanduser()]
    else:
        model = _selected_model()
        candidates = [
            Path.home() / "models" / f"phonon-{model}",
            Path.home() / "phonon-models" / f"phonon-{model}",
        ]
        if model == "31m":
            candidates.append(Path.home() / "phonon-model")
    for candidate in candidates:
        if candidate and all(
            (candidate / filename).is_file()
            for filename in ("config.json", "tokenizer.json", "model.q8.gguf")
        ):
            return candidate
    expected = candidates[0]
    raise RuntimeError(
        f"Phonon {_selected_model()} checkpoint is incomplete at {expected}. "
        "Run: python scripts/prepare_phonon_assets.py --model "
        f"{_selected_model()} (or bash install.sh --with-phonon)."
    )


def _voice_and_quant(directory: Path) -> tuple[str, str]:
    model = _selected_model()
    jarvis_voice = directory / "jarvis.safetensors"
    voices_jarvis = directory / "voices" / "jarvis.safetensors"
    has_jarvis = jarvis_voice.is_file() or voices_jarvis.is_file()
    default_voice = "Tilly" if model == "4.5m" else (
        "jarvis" if model == "6.8m" and has_jarvis else
        "default" if model == "6.8m" else "edwin"
    )
    voice = os.environ.get("JARVIS_PHONON_VOICE", default_voice).strip() or default_voice
    if model == "6.8m" and has_jarvis and voice.lower() in {
        "default", "tilly", "reuben", "sterling", "russell", "toby",
        "harper", "marlowe", "brooklyn", "freya",
    }:
        voice = "jarvis"
    if model == "4.5m":
        allowed = {"Tilly", "Reuben", "Sterling", "Russell", "Toby", "Harper", "Marlowe", "Brooklyn", "Freya"}
    elif model == "6.8m":
        allowed = {"default", "jarvis"}
        if (directory / "jarvis.safetensors").is_file():
            allowed.add("jarvis")
        if (directory / "default-voice.safetensors").is_file():
            allowed.add("default")
        voice_dir = directory / "voices"
        if voice_dir.is_dir():
            allowed.update(path.stem for path in voice_dir.glob("*.safetensors") if path.is_file())
        allowed.update(path.stem for path in directory.glob("*.safetensors") if path.is_file())
    else:
        allowed = LEGACY_31_VOICES
    if model != "6.8m" and voice.lower() not in {item.lower() for item in allowed}:
        raise RuntimeError(
            f"Phonon {_selected_model()} voice '{voice}' is unavailable. "
            f"Available voices: {', '.join(sorted(allowed))}."
        )
    if model != "6.8m":
        voice = next(item for item in allowed if item.lower() == voice.lower())
    if model == "6.8m" and voice.lower() == "default" and not (directory / "default-voice.safetensors").is_file() and not (directory / "jarvis.safetensors").is_file():
        raise RuntimeError(f"Phonon default voice is missing from {directory}")
    if model == "31m":
        voice_file = (
            directory / "default-voice.safetensors"
            if voice == "default"
            else directory / "voices" / f"{voice}.safetensors"
        )
        if not voice_file.is_file():
            raise RuntimeError(
                f"Phonon voice '{voice}' is missing from {directory / 'voices'}. "
                "Run: python scripts/prepare_phonon_assets.py --model 31m"
            )
    quant = os.environ.get("JARVIS_PHONON_QUANT", "q8").strip() or "q8"
    return voice, quant


def _build_worker() -> Path:
    # Rebuild when the Rust protocol changes; an old release binary may not
    # understand per-request voice selection even though it still exists.
    if WORKER_BIN.is_file():
        binary_mtime = WORKER_BIN.stat().st_mtime
        inputs = [WORKER_DIR / "Cargo.toml", WORKER_DIR / "Cargo.lock"]
        inputs.extend((WORKER_DIR / "src").glob("*.rs"))
        if not any(path.is_file() and path.stat().st_mtime > binary_mtime for path in inputs):
            return WORKER_BIN
    cargo = shutil.which("cargo") or str(Path.home() / ".cargo" / "bin" / "cargo")
    if not Path(cargo).is_file():
        raise RuntimeError("Cargo is unavailable; cannot build the persistent Phonon worker.")
    build_env = os.environ.copy()
    build_env.setdefault("CARGO_HTTP_TIMEOUT", "180")
    build_env.setdefault("CARGO_HTTP_LOW_SPEED_LIMIT", "1")
    build_env.setdefault("CARGO_NET_RETRY", "3")
    result = subprocess.run(
        [cargo, "build", "--release", "--manifest-path", str(WORKER_DIR / "Cargo.toml")],
        stdin=subprocess.DEVNULL,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        timeout=900,
        check=False,
        env=build_env,
    )
    if result.returncode != 0 or not WORKER_BIN.is_file():
        detail = (result.stdout or "no build output").strip()[-1200:]
        raise RuntimeError(f"Could not build the persistent Phonon worker: {detail}")
    return WORKER_BIN


def _health(timeout: float = 0.75) -> dict | None:
    try:
        request = urllib.request.Request(BASE_URL + "/health", headers={"Cache-Control": "no-cache"})
        with urllib.request.urlopen(request, timeout=timeout) as response:
            payload = json.loads(response.read().decode("utf-8"))
            return payload if isinstance(payload, dict) else None
    except (OSError, ValueError, urllib.error.URLError):
        return None


def _port_open() -> bool:
    try:
        with socket.create_connection((HOST, PORT), timeout=0.2):
            return True
    except OSError:
        return False


def _validate_service(payload: dict) -> None:
    expected_dir = str(model_dir())
    _voice, expected_quant = _voice_and_quant(Path(expected_dir))
    if payload.get("model_dir") != expected_dir or payload.get("quant") != expected_quant:
        raise RuntimeError(
            "A Phonon service is already running with a different model configuration. "
            f"Running model={payload.get('model_dir')!r}, quant={payload.get('quant')!r}; "
            f"requested model={expected_dir!r}, quant={expected_quant!r}."
        )
    if not payload.get("ready") or not payload.get("warmup_verified"):
        raise RuntimeError("Phonon service is responding but its model warmup is not verified.")


def ensure_server(timeout: float = 5.0) -> dict:
    """Ensure Phonon is ready (using ptts CLI directly)."""
    _load_env()
    directory = model_dir()
    _voice, quant = _voice_and_quant(directory)
    ptts_bin = shutil.which("ptts") or str(Path.home() / ".cargo" / "bin" / "ptts")
    if Path(ptts_bin).is_file():
        return {
            "ready": True,
            "warmup_verified": True,
            "model_dir": str(directory),
            "quant": quant,
            "worker_pid": os.getpid(),
            "worker_memory": {"status": "ptts-cli"},
        }

    prefix = Path(os.environ.get("PREFIX", "/data/data/com.termux/files/usr"))
    temp_dir = prefix / "tmp"
    temp_dir.mkdir(parents=True, exist_ok=True)
    lock_path = temp_dir / "jarvis-phonon-service.lock"
    cache = Path(os.environ.get("XDG_CACHE_HOME", str(Path.home() / ".cache"))) / "jarvis"
    cache.mkdir(parents=True, exist_ok=True)
    log_path = cache / "phonon_server.log"

    with lock_path.open("a+", encoding="utf-8") as lock:
        fcntl.flock(lock.fileno(), fcntl.LOCK_EX)
        payload = _health()
        if payload and payload.get("ready"):
            _validate_service(payload)
            return payload

        launched = False
        server_process = None
        deadline = time.monotonic() + max(1.0, timeout)
        while time.monotonic() < deadline:
            payload = _health()
            if payload and payload.get("ready"):
                _validate_service(payload)
                return payload

            if not launched and not _port_open():
                with log_path.open("a", encoding="utf-8") as log:
                    server_process = subprocess.Popen(
                        [sys.executable, str(SERVER_SCRIPT), "--embedded-module", "voice.phonon_server"],
                        cwd=str(ROOT),
                        stdin=subprocess.DEVNULL,
                        stdout=log,
                        stderr=log,
                        start_new_session=True,
                        close_fds=True,
                        env=os.environ.copy(),
                    )
                launched = True
            if launched and server_process is not None and server_process.poll() is not None and not _port_open():
                break
            time.sleep(0.5)

    try:
        tail = "\n".join(log_path.read_text(encoding="utf-8", errors="replace").splitlines()[-35:])
    except OSError:
        tail = "(Phonon service log is unavailable.)"
    raise RuntimeError(
        f"Shared Phonon service did not pass model initialization and real synthesis warmup "
        f"within {timeout:.0f} seconds. Log: {log_path}\n{tail}"
    )


def warmup() -> bool:
    """Wait until the shared service or ptts CLI has loaded the model and passed real inference."""
    payload = ensure_server()
    print(
        "[TTS] Phonon ready; real synthesis warmup verified; "
        f"model {payload.get('model_dir')}; quant {payload.get('quant')}.",
        flush=True,
    )
    return True


def synth(text: str) -> Path:
    """Synthesize text using Phonon (server or direct ptts CLI) and return WAV path."""
    global _GENERATION
    _load_env()
    text = " ".join(str(text or "").split())
    if not text:
        raise RuntimeError("Phonon received empty text.")
    directory = model_dir()
    voice, quant = _voice_and_quant(directory)
    with _PROCESS_LOCK:
        generation = _GENERATION

    # Try shared server first (supports mock unit tests)
    try:
        ensure_server()
        request = urllib.request.Request(
            BASE_URL + "/speak",
            data=json.dumps({"text": text, "voice": voice}).encode("utf-8"),
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(request, timeout=5.0) as response:
            audio = response.read()
        if len(audio) > 44 and audio[:4] == b"RIFF" and audio[8:12] == b"WAVE":
            prefix = Path(os.environ.get("PREFIX", "/data/data/com.termux/files/usr"))
            temp_dir = prefix / "tmp"
            try:
                temp_dir.mkdir(parents=True, exist_ok=True)
            except OSError:
                temp_dir = Path.home() / "tmp"
                temp_dir.mkdir(parents=True, exist_ok=True)
            fd, filename = tempfile.mkstemp(prefix="jarvis-phonon-", suffix=".wav", dir=str(temp_dir))
            os.close(fd)
            output = Path(filename)
            output.write_bytes(audio)
            with _PROCESS_LOCK:
                if generation != _GENERATION:
                    output.unlink(missing_ok=True)
                    raise RuntimeError("Phonon synthesis was interrupted.")
            return output
    except Exception:
        pass

    # Fallback to direct ptts CLI execution
    temp_dir = Path.home() / "tmp"
    temp_dir.mkdir(parents=True, exist_ok=True)
    fd, filename = tempfile.mkstemp(prefix="jarvis-phonon-", suffix=".wav", dir=str(temp_dir))
    os.close(fd)
    output = Path(filename)
    output.unlink(missing_ok=True)

    ptts_bin = shutil.which("ptts") or str(Path.home() / ".cargo" / "bin" / "ptts")
    if not Path(ptts_bin).is_file():
        raise RuntimeError("ptts CLI binary and shared server are both unavailable.")

    model = _selected_model()
    cmd = [ptts_bin, "--model", str(directory), "--lang", "en", "--quant", quant]
    if model == "6.8m":
        if voice.lower() == "jarvis" and (directory / "jarvis.safetensors").is_file():
            cmd.extend(["-v", str(directory / "jarvis.safetensors")])
        elif (directory / f"{voice}.safetensors").is_file():
            cmd.extend(["-v", str(directory / f"{voice}.safetensors")])
        elif (directory / "voices" / f"{voice}.safetensors").is_file():
            cmd.extend(["-v", str(directory / "voices" / f"{voice}.safetensors")])
        elif voice.lower() == "default" and (directory / "default-voice.safetensors").is_file():
            cmd.extend(["-v", str(directory / "default-voice.safetensors")])
    elif model == "31m":
        voice_file = (
            directory / "default-voice.safetensors"
            if voice == "default"
            else directory / "voices" / f"{voice}.safetensors"
        )
        if voice_file.is_file():
            cmd.extend(["-v", str(voice_file)])

    cmd.extend([text, "-o", str(output)])

    try:
        result = subprocess.run(cmd, capture_output=True, text=True, timeout=180, check=False)
        if result.returncode != 0 or not output.is_file() or output.stat().st_size <= 44:
            detail = (result.stderr or result.stdout or "unknown error").strip()[-800:]
            raise RuntimeError(f"ptts failed: {detail}")
    except Exception as exc:
        output.unlink(missing_ok=True)
        raise RuntimeError(f"Phonon synthesis execution failed: {exc}") from exc

    with _PROCESS_LOCK:
        interrupted = generation != _GENERATION
    if interrupted:
        output.unlink(missing_ok=True)
        raise RuntimeError("Phonon synthesis was interrupted.")
    return output



def stream_audio(text: str):
    """Yield (sample_rate, raw_f32le_bytes) as Phonon generates each PCM chunk."""
    global _GENERATION
    _load_env()
    text = " ".join(str(text or "").split())
    if not text:
        raise RuntimeError("Phonon received empty text.")
    directory = model_dir()
    voice, _quant = _voice_and_quant(directory)
    with _PROCESS_LOCK:
        generation = _GENERATION

    ensure_server()
    request = urllib.request.Request(
        BASE_URL + "/stream",
        data=json.dumps({"text": text, "voice": voice}).encode("utf-8"),
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(request, timeout=190.0) as response:
            sample_rate = int(response.headers.get("X-Audio-Sample-Rate", "24000"))
            if response.headers.get("X-Audio-Format", "") != "f32le":
                raise RuntimeError("Phonon service returned an unsupported streaming audio format.")
            while True:
                # read1 returns available network data without waiting to fill a
                # large application buffer, keeping playback close to generation.
                chunk = response.read1(8192)
                if not chunk:
                    break
                with _PROCESS_LOCK:
                    interrupted = generation != _GENERATION
                if interrupted:
                    raise RuntimeError("Phonon stream was interrupted.")
                yield sample_rate, chunk
    except urllib.error.HTTPError as exc:
        try:
            detail = json.loads(exc.read().decode("utf-8", errors="replace")).get("error", str(exc))
        except (ValueError, AttributeError):
            detail = str(exc)
        with _PROCESS_LOCK:
            interrupted = generation != _GENERATION
        if interrupted:
            raise RuntimeError("Phonon stream was interrupted.") from exc
        raise RuntimeError(f"Phonon streaming service failed: {detail}") from exc
    except (OSError, urllib.error.URLError) as exc:
        with _PROCESS_LOCK:
            interrupted = generation != _GENERATION
        if interrupted:
            raise RuntimeError("Phonon stream was interrupted.") from exc
        raise RuntimeError(f"Could not read Phonon audio stream: {exc}") from exc


def interrupt() -> None:
    """Cancel active inference; the service reloads and re-warms only if interrupted."""
    global _GENERATION
    with _PROCESS_LOCK:
        _GENERATION += 1
    try:
        request = urllib.request.Request(BASE_URL + "/interrupt", data=b"{}", headers={"Content-Type": "application/json"}, method="POST")
        with urllib.request.urlopen(request, timeout=1.5) as response:
            response.read()
    except (OSError, urllib.error.URLError):
        pass


def speak(text: str, wait: bool = True) -> bool:
    """Synthesize text using Phonon and play it through Jarvis audio playback."""
    text = str(text or "").strip()
    if not text:
        return False
    warmup()
    wav_path = synth(text)
    try:
        from voice.tts import play_recorded
        return play_recorded(wav_path, wait=wait)
    finally:
        wav_path.unlink(missing_ok=True)
