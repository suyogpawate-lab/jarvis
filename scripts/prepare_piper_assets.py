#!/usr/bin/env python3
"""Keep Piper runtime assets inside the JARVIS repository.

Existing external files are copied, not moved or deleted. Termux's shared
libraries are never overwritten; only the private Piper bundle is copied.
"""
import os
import shutil
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ENV_FILE = ROOT / ".env"
PREFIX = Path(os.environ.get("PREFIX", "/data/data/com.termux/files/usr")).expanduser()
OLD_LIB = Path.home() / ".local/opt/piper-tts-cli/data/data/com.termux/files/usr/lib"
OLD_MODELS = Path.home() / "piper_models"
DEFAULT_MODEL = "en_GB-alan-medium.onnx"
TARGET_LIB_DIR = ROOT / "lib/piper"
TARGET_MODEL_DIR = ROOT / "models/piper"
TARGET_ESPEAK = ROOT / "voice/data/espeak-ng-data"
TARGET_OUTPUT = ROOT / "cache/piper"


def env_values():
    values = {}
    if ENV_FILE.is_file():
        for line in ENV_FILE.read_text(encoding="utf-8").splitlines():
            stripped = line.strip()
            if not stripped or stripped.startswith("#") or "=" not in stripped:
                continue
            key, value = stripped.split("=", 1)
            values[key.strip()] = value.strip().strip("\"'").replace("\\$", "$")
    return values


def copy_file_if_missing(source, target):
    source, target = Path(source).expanduser(), Path(target)
    if source.is_file() and not target.exists():
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source, target)
        print(f"[PIPER] Copied {source} -> {target}")


def merge_tree_missing(source, target):
    source, target = Path(source).expanduser(), Path(target)
    if not source.is_dir():
        return
    target.mkdir(parents=True, exist_ok=True)
    for item in source.iterdir():
        dest = target / item.name
        if item.is_dir():
            merge_tree_missing(item, dest)
        elif item.is_file() and not dest.exists():
            shutil.copy2(item, dest)


def write_env(values, model_path, config_path):
    if not ENV_FILE.exists():
        return
    keys = {
        "JARVIS_PIPER_LIBRARY": str(TARGET_LIB_DIR / "libpiper.so"),
        "JARVIS_PIPER_MODEL": str(model_path),
        "JARVIS_PIPER_CONFIG": str(config_path),
        "JARVIS_ESPEAK_DATA": str(TARGET_ESPEAK),
        "JARVIS_PIPER_OUTPUT_DIR": str(TARGET_OUTPUT),
    }
    lines = ENV_FILE.read_text(encoding="utf-8").splitlines()
    seen = set()
    updated = []
    for line in lines:
        stripped = line.strip()
        if stripped and not stripped.startswith("#") and "=" in stripped:
            key = stripped.split("=", 1)[0].strip()
            if key in keys:
                updated.append(f"{key}={keys[key]}")
                seen.add(key)
                continue
        updated.append(line)
    for key, value in keys.items():
        if key not in seen:
            updated.append(f"{key}={value}")
    ENV_FILE.write_text("\n".join(updated) + "\n", encoding="utf-8")


def main():
    for directory in (TARGET_LIB_DIR, TARGET_MODEL_DIR, TARGET_ESPEAK, TARGET_OUTPUT):
        directory.mkdir(parents=True, exist_ok=True)

    values = env_values()
    configured_library = Path(values.get("JARVIS_PIPER_LIBRARY") or os.environ.get("JARVIS_PIPER_LIBRARY") or OLD_LIB / "libpiper.so").expanduser()
    configured_model = Path(values.get("JARVIS_PIPER_MODEL") or os.environ.get("JARVIS_PIPER_MODEL") or OLD_MODELS / DEFAULT_MODEL).expanduser()
    configured_config = Path(values.get("JARVIS_PIPER_CONFIG") or os.environ.get("JARVIS_PIPER_CONFIG") or str(configured_model) + ".json").expanduser()
    configured_espeak = Path(values.get("JARVIS_ESPEAK_DATA") or os.environ.get("JARVIS_ESPEAK_DATA") or PREFIX / "share/espeak-ng-data").expanduser()

    # Copy the Piper library and sibling shared objects, including a private
    # ONNX Runtime when shipped beside it. Never copy the whole Termux lib dir.
    library_sources = []
    if OLD_LIB.is_dir():
        library_sources.append(OLD_LIB)
    if configured_library.is_file():
        library_sources.append(configured_library.parent)
    prefix_lib = PREFIX / "lib"
    for source_dir in library_sources:
        if source_dir == prefix_lib:
            continue
        if source_dir.is_dir():
            for item in source_dir.iterdir():
                if item.is_file() and (item.name.endswith(".so") or ".so." in item.name):
                    copy_file_if_missing(item, TARGET_LIB_DIR / item.name)
    copy_file_if_missing(configured_library, TARGET_LIB_DIR / "libpiper.so")

    if not configured_model.is_file():
        raise SystemExit(f"[PIPER] Selected model does not exist: {configured_model}")
    if not configured_config.is_file():
        raise SystemExit(f"[PIPER] Matching model config does not exist: {configured_config}")

    # Keep catalogue-managed voices in their language/name folders. They are
    # already inside the repository and should not be duplicated or flattened.
    try:
        configured_model.resolve().relative_to(TARGET_MODEL_DIR.resolve())
        target_model = configured_model
        same_model = True
    except (OSError, ValueError):
        target_model = TARGET_MODEL_DIR / configured_model.name
        try:
            same_model = target_model.resolve() == configured_model.resolve()
        except OSError:
            same_model = False
    if not same_model and target_model.exists():
        import hashlib
        digest = hashlib.sha256(configured_model.read_bytes()).hexdigest()[:8]
        target_model = TARGET_MODEL_DIR / (
            f"{configured_model.stem}-{digest}{configured_model.suffix}"
        )
    if not same_model:
        shutil.copy2(configured_model, target_model)
        print(f"[PIPER] Selected voice copied to {target_model}")

    target_config = Path(str(target_model) + ".json")
    try:
        same_config = target_config.resolve() == configured_config.resolve()
    except OSError:
        same_config = False
    if not same_config:
        shutil.copy2(configured_config, target_config)
        print(f"[PIPER] Matching config copied to {target_config}")

    espeak_source = configured_espeak if configured_espeak.is_dir() and any(configured_espeak.iterdir()) else PREFIX / "share/espeak-ng-data"
    merge_tree_missing(espeak_source, TARGET_ESPEAK)

    # Standardize configuration to repository-local paths; the original
    # external files are intentionally left intact.
    write_env(values, target_model, target_config)
    print(f"[PIPER] Repository asset paths prepared under {ROOT}")
    print("[PIPER] Missing source assets are not downloaded automatically.")


if __name__ == "__main__":
    main()
