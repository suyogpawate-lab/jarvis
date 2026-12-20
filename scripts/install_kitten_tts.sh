#!/data/data/com.termux/files/usr/bin/bash
# Idempotent KittenTTS Pico installer. Preserves existing cache and voice settings.
set -Eeuo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PYTHON="${PYTHON:-python3}"
say(){ printf '[KITTEN] %s\n' "$*"; }
fail(){ printf '[KITTEN ERROR] %s\n' "$*" >&2; exit 1; }

command -v "$PYTHON" >/dev/null 2>&1 || fail "Python 3 is unavailable"
if ! "$PYTHON" -c 'import onnxruntime, soundfile; from kittenml import KittenTTS' >/dev/null 2>&1; then
  say "KittenTTS import/dependency check failed; installing only missing runtime distribution(s)"
  "$PYTHON" -m pip install --disable-pip-version-check --no-cache-dir kittenml soundfile
fi
"$PYTHON" -c 'import onnxruntime, soundfile; from kittenml import KittenTTS' >/dev/null 2>&1 || fail "KittenTTS runtime still cannot be imported"

CACHE="$("$PYTHON" - "$ROOT/.env" "$ROOT/cache/huggingface" <<'PY'
import re,sys
from pathlib import Path
env=Path(sys.argv[1]); value=""
if env.is_file():
    for line in env.read_text(errors="ignore").splitlines():
        m=re.match(r"\s*JARVIS_KITTEN_CACHE\s*=\s*(.*?)\s*$",line)
        if m:
            value=m.group(1).strip().strip("'\"")
            break
print(value or sys.argv[2])
PY
)"
MODEL="$("$PYTHON" - "$ROOT/.env" <<'PY'
import re,sys
from pathlib import Path
env=Path(sys.argv[1]); value=""
if env.is_file():
    for line in env.read_text(errors="ignore").splitlines():
        m=re.match(r"\s*JARVIS_KITTEN_MODEL\s*=\s*(.*?)\s*$",line)
        if m:
            value=m.group(1).strip().strip("'\"")
            break
print(value or "KittenML/kitten-tts-2-pico")
PY
)"
mkdir -p "$CACHE" "$ROOT/cache/nltk_data"
export HF_HOME="$CACHE"
export NLTK_DATA="$ROOT/cache/nltk_data"

# Do not replace an existing NLTK data directory; fetch only missing corpora.
"$PYTHON" - <<'PY'
import nltk, os
from pathlib import Path
root=Path(os.environ["NLTK_DATA"])
root.mkdir(parents=True, exist_ok=True)
for resource, lookup in (
    ("averaged_perceptron_tagger_eng", "taggers/averaged_perceptron_tagger_eng"),
    ("punkt_tab", "tokenizers/punkt_tab"),
):
    try:
        nltk.data.find(lookup)
        print(f"[KITTEN] NLTK resource already present: {resource}")
    except LookupError:
        print(f"[KITTEN] Downloading missing NLTK resource: {resource}")
        if not nltk.download(resource, download_dir=str(root), quiet=True):
            raise SystemExit(f"Could not install NLTK resource {resource}")
PY

# Constructing the configured Pico model downloads only the model files required
# by that model ID and reuses the Hugging Face cache on subsequent runs.
say "Checking/loading model cache for $MODEL"
"$PYTHON" - "$MODEL" <<'PY'
import sys
from kittenml import KittenTTS
model=KittenTTS(sys.argv[1])
voices=getattr(model, "available_voices", None)
if not voices:
    raise SystemExit("KittenTTS loaded but returned no available voices")
print("[KITTEN] Model loaded; voice catalog is available.")
PY
say "KittenTTS runtime and configured model are ready"
