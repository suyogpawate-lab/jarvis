#!/usr/bin/env python3
"""Prepare compact Gradium Phonon checkpoints for JARVIS on Termux.

Use --archive with the supplied models.zip for an offline import. Without an
archive, official Hugging Face files are downloaded; HF_TOKEN may be required.
"""
from __future__ import annotations
import argparse, os, shutil, sys, time, urllib.error, urllib.request, zipfile
from pathlib import Path, PurePosixPath

MODEL_ROOT = Path(os.environ.get("JARVIS_PHONON_ROOT", str(Path.home() / "phonon-models"))).expanduser()
ARCHIVE = os.environ.get("JARVIS_PHONON_ARCHIVE", "").strip()
SPECS = {
    "4.5m": {"folder": "phonon-4.5m", "repo": "gradium/phonon-4.5m-en-9voices",
             "files": {"config.json": 100, "tokenizer.json": 100_000, "model.q8.gguf": 10_000_000}},
    "6.8m": {"folder": "phonon-6.8m", "repo": "gradium/phonon-6.8m-en",
             "files": {"config.json": 100, "tokenizer.json": 100_000, "model.q8.gguf": 13_000_000,
                       "default-voice.safetensors": 1000}},
}
LEGACY_REPO = "gradium/phonon-31m-en"
LEGACY_VOICES = {"edwin":"zUCxzrOrugTSis03","toby":"dME3IWyZBvmh1n1q","aldric":"gSgG5Tor0GPEnqzC",
                 "trevor":"0zLApsZfVLLNaEGl","hugh":"YyKcxPG7iIgS3jsK","spencer":"JOW0vchyswkQUMDS",
                 "bramwell":"y2eiKxtQo2B67deU"}

def download(url: str, destination: Path, minimum_size: int) -> None:
    if destination.is_file() and destination.stat().st_size >= minimum_size:
        print(f"[PHONON] Already present: {destination}")
        return
    destination.parent.mkdir(parents=True, exist_ok=True)
    partial = destination.with_name(destination.name + ".part")
    headers = {"User-Agent":"JARVIS-Phonon-Setup/2.0"}
    token = os.environ.get("HF_TOKEN", "").strip()
    if token: headers["Authorization"] = f"Bearer {token}"
    last_error = None
    for attempt in range(1, 4):
        try:
            request = urllib.request.Request(url, headers=headers)
            with urllib.request.urlopen(request, timeout=90) as response, partial.open("wb") as out:
                while True:
                    block = response.read(1024 * 1024)
                    if not block: break
                    out.write(block)
            size = partial.stat().st_size
            if size < minimum_size: raise RuntimeError(f"download too small ({size} bytes)")
            partial.replace(destination)
            print(f"[PHONON] Downloaded {destination.name} ({size:,} bytes)")
            return
        except (OSError, urllib.error.URLError, TimeoutError, RuntimeError) as exc:
            last_error = exc
            partial.unlink(missing_ok=True)
            if attempt < 3:
                print(f"[PHONON] Retry {attempt}/3: {exc}", file=sys.stderr)
                time.sleep(attempt * 2)
    raise RuntimeError(f"Could not download {destination.name}: {last_error}. "
                       "Accept the model terms and set HF_TOKEN, or import models.zip with --archive.")

def archive_member(zf: zipfile.ZipFile, folder: str, filename: str) -> str | None:
    suffix = f"models/{folder}/{filename}"
    for item in zf.namelist():
        normalized = str(PurePosixPath(item))
        if normalized == suffix or normalized.endswith("/" + suffix): return item
    return None

def import_archive(archive: Path, model: str, destination: Path) -> None:
    spec = SPECS[model]
    destination.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(archive) as zf:
        for filename, minimum in spec["files"].items():
            member = archive_member(zf, spec["folder"], filename)
            if member is None: raise RuntimeError(f"{archive} lacks {spec['folder']}/{filename}")
            target = destination / filename
            with zf.open(member) as src, target.open("wb") as dst: shutil.copyfileobj(src, dst)
            if target.stat().st_size < minimum: raise RuntimeError(f"Incomplete archive asset: {member}")
            print(f"[PHONON] Imported {filename} ({target.stat().st_size:,} bytes)")
        if model == "6.8m":
            # Import every custom voice embedding supplied at the model root or in voices/.
            model_marker = f"models/{spec['folder']}/"
            voice_members = []
            for item in zf.namelist():
                normalized = str(PurePosixPath(item))
                marker_at = normalized.find(model_marker)
                if marker_at < 0:
                    continue
                relative = normalized[marker_at + len(model_marker):]
                relative_path = PurePosixPath(relative)
                if relative_path.suffix != ".safetensors" or relative_path.name == "default-voice.safetensors":
                    continue
                if len(relative_path.parts) == 1 or (
                    len(relative_path.parts) == 2 and relative_path.parts[0] in {"voices", "embeddings"}
                ):
                    voice_members.append((item, relative_path.name))
            seen = set()
            for member, filename in voice_members:
                if filename.lower() in seen:
                    continue
                seen.add(filename.lower())
                target = destination / "voices" / filename
                target.parent.mkdir(parents=True, exist_ok=True)
                with zf.open(member) as src, target.open("wb") as dst:
                    shutil.copyfileobj(src, dst)
                if target.stat().st_size < 1000:
                    raise RuntimeError(f"Incomplete Phonon voice embedding: {member}")
                print(f"[PHONON] Imported voice {target.stem} ({target.stat().st_size:,} bytes)")

def prepare_small(model: str, archive: Path | None) -> None:
    spec = SPECS[model]
    configured_dir = os.environ.get("JARVIS_PHONON_DIR", "").strip()
    destination = Path(configured_dir).expanduser() if configured_dir else MODEL_ROOT / spec["folder"]
    if archive:
        import_archive(archive, model, destination)
    else:
        base = f"https://huggingface.co/{spec['repo']}/resolve/main"
        for filename, minimum in spec["files"].items():
            download(f"{base}/{filename}", destination / filename, minimum)
    (destination / "MODEL-LICENSE.txt").write_text(
        "Model weights, tokenizer and included voice assets: CC BY-NC 4.0 (non-commercial). "
        "https://creativecommons.org/licenses/by-nc/4.0/\nRuntime source is separately licensed MIT OR Apache-2.0.\n",
        encoding="utf-8")
    print(f"[PHONON] {model} ready at {destination}")

def prepare_legacy() -> None:
    destination = Path(os.environ.get("JARVIS_PHONON_DIR", str(Path.home() / "phonon-model"))).expanduser()
    base = f"https://huggingface.co/{LEGACY_REPO}/resolve/main"
    for filename, minimum in {"config.json":100,"tokenizer.json":100,"default-voice.safetensors":1000,
                              "model.q8.gguf":50_000_000}.items():
        download(f"{base}/{filename}", destination / filename, minimum)
    voices_url = "https://huggingface.co/gradium/phonon-voices/resolve/main/voices"
    for name, voice_id in LEGACY_VOICES.items():
        download(f"{voices_url}/{voice_id}.safetensors", destination / "voices" / f"{name}.safetensors", 1000)
    print(f"[PHONON] Legacy 31m checkpoint ready at {destination}")

def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", choices=("4.5m","6.8m","31m","all"), default="all")
    parser.add_argument("--archive", type=Path, default=Path(ARCHIVE).expanduser() if ARCHIVE else None,
                        help="models.zip supplied with the two compact checkpoints")
    args = parser.parse_args()
    if args.archive and not args.archive.is_file():
        print(f"[PHONON ERROR] Archive not found: {args.archive}", file=sys.stderr)
        return 2
    try:
        selected = ("4.5m","6.8m") if args.model == "all" else (args.model,)
        for model in selected: prepare_small(model, args.archive)
        if args.model == "31m": prepare_legacy()
    except Exception as exc:
        print(f"[PHONON ERROR] {exc}", file=sys.stderr)
        return 1
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
