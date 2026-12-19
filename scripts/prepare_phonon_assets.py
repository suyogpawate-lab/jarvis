#!/usr/bin/env python3
"""Prepare compact Gradium Phonon checkpoints from the locally supplied ZIP only.

This utility is intentionally offline: it never downloads model files.
"""
from __future__ import annotations
import argparse, os, shutil, sys, zipfile
from pathlib import Path, PurePosixPath

MODEL_ROOT = Path(os.environ.get("JARVIS_PHONON_ROOT", str(Path.home() / "phonon-models"))).expanduser()
ARCHIVE = os.environ.get("JARVIS_PHONON_ARCHIVE", "").strip()
SPECS = {
    "4.5m": {"folder": "phonon-4.5m",
             "files": {"config.json": 100, "tokenizer.json": 100_000, "model.q8.gguf": 10_000_000}},
    "6.8m": {"folder": "phonon-6.8m",
             "files": {"config.json": 100, "tokenizer.json": 100_000, "model.q8.gguf": 13_000_000,
                       "default-voice.safetensors": 1000}},
}
LEGACY_REPO = "gradium/phonon-31m-en"
LEGACY_VOICES = {"edwin":"zUCxzrOrugTSis03","toby":"dME3IWyZBvmh1n1q","aldric":"gSgG5Tor0GPEnqzC",
                 "trevor":"0zLApsZfVLLNaEGl","hugh":"YyKcxPG7iIgS3jsK","spencer":"JOW0vchyswkQUMDS",
                 "bramwell":"y2eiKxtQo2B67deU"}

def find_archive(explicit: Path | None = None) -> Path:
    candidates = []
    if explicit:
        candidates.append(explicit.expanduser())
    if ARCHIVE:
        candidates.append(Path(ARCHIVE).expanduser())
    candidates.extend([
        Path(__file__).resolve().parents[1] / "models.zip",
        Path(__file__).resolve().parents[1] / "assets" / "models.zip",
        Path.home() / "models.zip",
        Path.home() / "phonon-models.zip",
        Path.home() / "storage" / "downloads" / "models.zip",
        Path("/sdcard/Download/models.zip"),
        Path("/storage/emulated/0/Download/models.zip"),
    ])
    seen = set()
    for candidate in candidates:
        key = str(candidate)
        if key in seen:
            continue
        seen.add(key)
        if candidate.is_file():
            print(f"[PHONON] Using supplied local archive: {candidate}")
            return candidate
    searched = "\\n".join(f"  - {item}" for item in candidates)
    raise RuntimeError("No supplied models.zip found. Checked these local paths:\\n" + searched)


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
    if archive is None:
        raise RuntimeError("Offline-only setup requires the supplied local models.zip.")
    import_archive(archive, model, destination)
    (destination / "MODEL-LICENSE.txt").write_text(
        "Model weights, tokenizer and included voice assets: CC BY-NC 4.0 (non-commercial). "
        "https://creativecommons.org/licenses/by-nc/4.0/\nRuntime source is separately licensed MIT OR Apache-2.0.\n",
        encoding="utf-8")
    print(f"[PHONON] {model} ready at {destination}")

def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", choices=("4.5m","6.8m","31m","all"), default="all")
    parser.add_argument("--archive", type=Path, default=None,
                        help="optional explicit path to the already supplied local models.zip")
    args = parser.parse_args()
    try:
        if args.model == "31m":
            raise RuntimeError("The legacy 31m model is not supported by this offline compact-model archive.")
        archive = find_archive(args.archive)
        selected = ("4.5m","6.8m") if args.model == "all" else (args.model,)
        for model in selected: prepare_small(model, archive)
    except Exception as exc:
        print(f"[PHONON ERROR] {exc}", file=sys.stderr)
        return 1
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
