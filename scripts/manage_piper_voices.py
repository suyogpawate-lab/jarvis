#!/usr/bin/env python3
"""Interactive official/community Piper voice installer for JARVIS.

Official models are read from rhasspy/piper-voices/voices.json. Only the
selected model is downloaded; the complete catalogue remains searchable.
Community models can be imported from HTTPS ONNX/config URLs or local files.
"""
from __future__ import annotations

import hashlib
import json
import os
import re
import shutil
import sys
import urllib.error
import urllib.request
from pathlib import Path
from urllib.parse import urlparse

ROOT = Path(__file__).resolve().parents[1]
VOICE_ROOT = ROOT / "models" / "piper"
CATALOG_URL = "https://huggingface.co/rhasspy/piper-voices/resolve/main/voices.json"
BASE_URL = "https://huggingface.co/rhasspy/piper-voices/resolve/main/"
USER_AGENT = "JARVIS-Piper-Voice-Installer/1.0"


def fetch_json(url: str):
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(request, timeout=45) as response:
        return json.loads(response.read().decode("utf-8"))


def download(url: str, target: Path, expected_md5: str | None = None,
             expected_size: int | None = None) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.is_file() and (expected_size is None or target.stat().st_size == expected_size):
        if expected_md5 is None or hashlib.md5(target.read_bytes()).hexdigest() == expected_md5:
            print(f"[PIPER] Already installed: {target.name}")
            return
    partial = target.with_name(target.name + ".part")
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    digest = hashlib.md5()
    size = 0
    try:
        with urllib.request.urlopen(request, timeout=90) as response, partial.open("wb") as out:
            while True:
                block = response.read(1024 * 1024)
                if not block:
                    break
                out.write(block)
                digest.update(block)
                size += len(block)
        if expected_size is not None and size != expected_size:
            raise RuntimeError(f"size mismatch for {target.name}: expected {expected_size}, got {size}")
        if expected_md5 and digest.hexdigest().lower() != expected_md5.lower():
            raise RuntimeError(f"MD5 checksum mismatch for {target.name}")
        if size < 1024:
            raise RuntimeError(f"downloaded file is unexpectedly small: {target.name}")
        partial.replace(target)
        print(f"[PIPER] Downloaded {target.name} ({size / 1024 / 1024:.1f} MiB)")
    except Exception:
        partial.unlink(missing_ok=True)
        raise


def save_env(model: Path, config: Path, community: bool = False) -> None:
    env_path = ROOT / ".env"
    lines = env_path.read_text(encoding="utf-8").splitlines() if env_path.is_file() else []
    values = {
        "JARVIS_PIPER_MODEL": str(model),
        "JARVIS_PIPER_CONFIG": str(config),
    }
    seen = set()
    output = []
    for line in lines:
        stripped = line.strip()
        if stripped and not stripped.startswith("#") and "=" in stripped:
            key = stripped.split("=", 1)[0].strip()
            if key in values:
                output.append(f"{key}={values[key]}")
                seen.add(key)
                continue
        output.append(line)
    for key, value in values.items():
        if key not in seen:
            output.append(f"{key}={value}")
    tmp = env_path.with_name(".env.piper.tmp")
    tmp.write_text("\n".join(output).rstrip() + "\n", encoding="utf-8")
    os.chmod(tmp, 0o600)
    os.replace(tmp, env_path)
    print(f"[PIPER] Selected {'community' if community else 'official'} voice: {model.stem}")


def display_label(entry: dict) -> str:
    lang = entry.get("language", {})
    return (f"{entry.get('key','?')} | {lang.get('name_english','?')} "
            f"({lang.get('code','?')}) | {entry.get('quality','?')} | "
            f"{entry.get('num_speakers',1)} speaker(s)")


def official_install(catalog: dict, query: str) -> tuple[Path, Path]:
    terms = query.lower().split()
    matches = []
    for key, entry in catalog.items():
        haystack = " ".join([
            key, entry.get("name", ""),
            entry.get("language", {}).get("name_english", ""),
            entry.get("language", {}).get("code", ""),
            entry.get("language", {}).get("country_english", ""),
            entry.get("quality", ""),
        ]).lower()
        if all(term in haystack for term in terms):
            matches.append(entry)
    matches.sort(key=lambda e: (
        {"medium": 0, "high": 1, "low": 2, "x_low": 3}.get(e.get("quality"), 9),
        e.get("key", ""),
    ))
    if not matches:
        raise RuntimeError("No official Piper voices matched that search.")
    print(f"\nOfficial catalogue: {len(matches)} matching model(s).")
    for index, entry in enumerate(matches[:40], 1):
        print(f"  {index:2}) {display_label(entry)}")
    if len(matches) > 40:
        print(f"  ... {len(matches)-40} more matches; narrow the search.")
    choice = input(f"Choose voice (1-{min(len(matches),40)}): ").strip()
    if not choice.isdigit() or not 1 <= int(choice) <= min(len(matches), 40):
        raise RuntimeError("Invalid voice selection.")
    entry = matches[int(choice)-1]
    key = entry["key"]
    files = entry.get("files", {})
    model_rel = next((name for name in files if name.endswith(".onnx")), None)
    config_rel = next((name for name in files if name.endswith(".onnx.json")), None)
    card_rel = next((name for name in files if name.endswith("/MODEL_CARD")), None)
    if not model_rel or not config_rel:
        raise RuntimeError(f"Official catalogue entry {key} has no ONNX/config pair.")
    folder = VOICE_ROOT / key
    model = folder / Path(model_rel).name
    config = Path(str(model) + ".json")
    model_meta, config_meta = files[model_rel], files[config_rel]
    download(BASE_URL + model_rel, model, model_meta.get("md5_digest"), model_meta.get("size_bytes"))
    download(BASE_URL + config_rel, config, config_meta.get("md5_digest"), config_meta.get("size_bytes"))
    if card_rel:
        try:
            card = folder / "MODEL_CARD"
            download(BASE_URL + card_rel, card, files[card_rel].get("md5_digest"),
                     files[card_rel].get("size_bytes"))
        except Exception as exc:
            print(f"[PIPER] Could not retrieve model card: {exc}")
    print("[PIPER] Review the model card for the voice's individual license and attribution terms.")
    save_env(model, config)
    return model, config


def _https_url(value: str, label: str) -> str:
    parsed = urlparse(value)
    if parsed.scheme != "https" or not parsed.netloc:
        raise RuntimeError(f"{label} must be an HTTPS URL.")
    return value


def community_install() -> tuple[Path, Path]:
    print("\nCommunity voice import")
    print("Provide the community creator's direct .onnx URL and matching .onnx.json URL.")
    print("Use only voices whose license and provenance you have checked.")
    name = input("Community voice name: ").strip()
    if not name:
        raise RuntimeError("A voice name is required.")
    slug = re.sub(r"[^A-Za-z0-9._-]+", "-", name).strip("-._")[:70]
    model_url = _https_url(input("ONNX model HTTPS URL: ").strip(), "Model URL")
    config_url = _https_url(input("Matching ONNX JSON HTTPS URL: ").strip(), "Config URL")
    card_url = input("Optional model-card/license HTTPS URL (Enter to skip): ").strip()
    if card_url:
        card_url = _https_url(card_url, "Model-card URL")
    folder = VOICE_ROOT / "community" / slug
    model = folder / f"{slug}.onnx"
    config = Path(str(model) + ".json")
    download(model_url, model)
    download(config_url, config)
    if card_url:
        try:
            download(card_url, folder / "MODEL_CARD")
        except Exception as exc:
            print(f"[PIPER] Could not download community model card: {exc}")
    else:
        print("[PIPER WARNING] No model card supplied. Verify license/attribution before use.")
    save_env(model, config, community=True)
    return model, config


def main() -> int:
    VOICE_ROOT.mkdir(parents=True, exist_ok=True)
    print("\nJARVIS Piper Voice Manager")
    print("  1) Search and install the complete official Piper voice catalogue")
    print("  2) Import an optional community voice (HTTPS model + config)")
    print("  3) Select an already-installed Piper voice")
    action = input("Choose [1]: ").strip() or "1"
    try:
        if action == "1":
            print("[PIPER] Fetching the official voice catalogue...")
            catalog = fetch_json(CATALOG_URL)
            print(f"[PIPER] Catalogue contains {len(catalog)} official voice/model entries.")
            query = input("Search language, country, voice name or quality (e.g. English medium): ").strip()
            if not query:
                query = "English medium"
            official_install(catalog, query)
        elif action == "2":
            community_install()
        elif action == "3":
            installed = sorted(VOICE_ROOT.rglob("*.onnx"))
            installed = [p for p in installed if Path(str(p)+".json").is_file()]
            if not installed:
                raise RuntimeError("No installed Piper voices found.")
            for index, path in enumerate(installed, 1):
                print(f"  {index}) {path.relative_to(VOICE_ROOT)}")
            selected = input(f"Choose voice (1-{len(installed)}): ").strip()
            if not selected.isdigit() or not 1 <= int(selected) <= len(installed):
                raise RuntimeError("Invalid voice selection.")
            model = installed[int(selected)-1]
            config = Path(str(model)+".json")
            save_env(model, config, "community" in model.parts)
        else:
            raise RuntimeError("Choose 1, 2 or 3.")
    except (OSError, ValueError, urllib.error.URLError, RuntimeError, KeyError) as exc:
        print(f"[PIPER ERROR] {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
