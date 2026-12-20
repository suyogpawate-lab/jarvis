#!/data/data/com.termux/files/usr/bin/bash
# Idempotent JARVIS runtime installer for Termux / Android ARM64.
# Personal data and model directories are never deleted or reset.
set -Eeuo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PREFIX="${PREFIX:-/data/data/com.termux/files/usr}"
PYTHON="${PYTHON:-python3}"
LOG="${ROOT}/data/install.log"
mkdir -p "${ROOT}/data"
touch "$LOG"

say()  { printf '\n[JARVIS INSTALL] %s\n' "$*"; }
ok()   { printf '[  OK  ] %s\n' "$*"; }
skip() { printf '[ SKIP ] %s\n' "$*"; }
warn() { printf '[ WARN ] %s\n' "$*" >&2; }
fail() { printf '[ FAIL ] %s\n' "$*" >&2; exit 1; }

command -v pkg >/dev/null 2>&1 || fail "Termux pkg was not found. Run this installer inside Termux."
command -v "$PYTHON" >/dev/null 2>&1 || fail "Python 3 is required to bootstrap JARVIS."

# Keep the existing private files intact; do not source .env or print secrets.
for private in ".env" "whatsapp/auth" "contacts.json" "priority_contacts.txt" "apps.json"; do
  if [ -e "$ROOT/$private" ]; then
    skip "Preserving $private"
  fi
done

say "Checking Termux system packages"
SYSTEM_PACKAGES=(
  python nodejs rust clang cmake pkg-config make git curl wget
  ffmpeg espeak-ng libsndfile openssl tmux mpv unzip
)
missing=()
for package in "${SYSTEM_PACKAGES[@]}"; do
  if dpkg-query -W -f='${Status}' "$package" 2>/dev/null | grep -q 'install ok installed'; then
    skip "$package already installed"
  else
    missing+=("$package")
  fi
done
if (("${#missing[@]}")); then
  say "Installing missing Termux packages: ${missing[*]}"
  pkg install -y "${missing[@]}" 2>&1 | tee -a "$LOG"
else
  ok "All required Termux packages are already installed"
fi

# Check Python importability first. pip is called only for missing modules.
say "Checking Python libraries"
missing_python=()
declare -A PY_DIST=(
  [requests]=requests
  [openai]=openai
  [rich]=rich
  [edge_tts]=edge-tts
  [flask]=flask
  [pypdf]=pypdf
  [numpy]=numpy
  [soundfile]=soundfile
  [PIL]=Pillow
)
for module in "${!PY_DIST[@]}"; do
  if "$PYTHON" -c "import importlib.util,sys; sys.exit(0 if importlib.util.find_spec(sys.argv[1]) else 1)" "$module" >/dev/null 2>&1; then
    skip "Python module $module is importable"
  else
    missing_python+=("${PY_DIST[$module]}")
  fi
done
if (("${#missing_python[@]}")); then
  say "Installing missing Python distributions: ${missing_python[*]}"
  "$PYTHON" -m pip install --disable-pip-version-check --no-cache-dir "${missing_python[@]}" 2>&1 | tee -a "$LOG"
else
  ok "Core Python libraries already satisfy import checks"
fi
"$PYTHON" -m pip check 2>&1 | tee -a "$LOG" || warn "pip reports an existing dependency conflict; review data/install.log"

say "Checking WhatsApp Node.js dependencies"
WA_DIR="$ROOT/whatsapp"
mkdir -p "$WA_DIR"
node_ok=1
for module in "@whiskeysockets/baileys" "ws" "qrcode-terminal"; do
  if (cd "$WA_DIR" && node -e "require.resolve(process.argv[1])" "$module" >/dev/null 2>&1); then
    skip "Node module $module already resolves"
  else
    node_ok=0
  fi
done
if [ "$node_ok" -eq 0 ]; then
  if [ -f "$WA_DIR/package-lock.json" ] && [ -f "$WA_DIR/package.json" ]; then
    (cd "$WA_DIR" && npm ci --omit=dev) 2>&1 | tee -a "$LOG"
  else
    (cd "$WA_DIR" && npm install --omit=dev --no-save @whiskeysockets/baileys ws qrcode-terminal) 2>&1 | tee -a "$LOG"
  fi
else
  ok "WhatsApp Node dependencies already satisfy require.resolve checks"
fi

say "Checking Phonon Rust CLI"
export PATH="$HOME/.cargo/bin:$PATH"
if command -v ptts >/dev/null 2>&1 && ptts --version 2>&1 | grep -q '0.9.0'; then
  skip "ptts 0.9.0 already installed"
else
  say "Installing required ptts 0.9.0 CLI"
  cargo install ptts --version 0.9.0 --locked --features cli 2>&1 | tee -a "$LOG"
fi

say "Checking compiled Phonon worker"
WORKER_SRC="$ROOT/voice/phonon_worker/src/main.rs"
WORKER_MANIFEST="$ROOT/voice/phonon_worker/Cargo.toml"
WORKER_BIN="$ROOT/voice/phonon_worker/target/release/jarvis-phonon-worker"
if [ ! -f "$WORKER_SRC" ] || [ ! -f "$WORKER_MANIFEST" ]; then
  warn "Phonon worker source/manifest is absent; leaving any installed worker untouched"
elif [ -x "$WORKER_BIN" ] && [ "$WORKER_BIN" -nt "$WORKER_SRC" ] && [ "$WORKER_BIN" -nt "$WORKER_MANIFEST" ]; then
  skip "Phonon worker binary is present and newer than its sources"
else
  say "Building the missing or stale Phonon worker for this device"
  cargo build --release --manifest-path "$WORKER_MANIFEST" 2>&1 | tee -a "$LOG"
  [ -x "$WORKER_BIN" ] || fail "Cargo returned without producing the Phonon worker"
  ok "Phonon worker built"
fi

say "Validating tracked runtime binaries and model assets"
for path in \
  "android-arm64/needle" \
  "android-arm64/needle3.cact" \
  "voice/assets/whistle.cact" \
  "voice/assets/sherpa/alan/tokens.txt" \
  "voice/assets/sherpa/bryce/tokens.txt"; do
  if [ -s "$ROOT/$path" ]; then
    skip "$path exists and is non-empty"
  else
    warn "$path is missing or empty; it was not replaced automatically"
  fi
done
if [ -f "$ROOT/android-arm64/needle" ]; then chmod u+x "$ROOT/android-arm64/needle" 2>/dev/null || true; fi

# Reuse the repository's embedded asset preparers for the configured backend.
# Do not switch providers, overwrite a selected model, or delete existing models.
provider="$("$PYTHON" - "$ROOT/.env" <<'PY'
import re,sys
from pathlib import Path
p=Path(sys.argv[1])
value=""
if p.is_file():
    for line in p.read_text(errors="ignore").splitlines():
        m=re.match(r"\s*JARVIS_TTS_PROVIDER\s*=\s*(.*?)\s*$",line)
        if m:
            value=m.group(1).strip().strip("'\"").lower()
print(value or "edge")
PY
)"
case "$provider" in
  phonon)
    model="$("$PYTHON" - "$ROOT/.env" <<'PY'
import re,sys
from pathlib import Path
v=""
p=Path(sys.argv[1])
if p.is_file():
  for line in p.read_text(errors="ignore").splitlines():
    m=re.match(r"\s*JARVIS_PHONON_MODEL\s*=\s*(.*?)\s*$",line)
    if m: v=m.group(1).strip().strip("'\"")
print(v or "4.5m")
PY
)"
    say "Checking configured Phonon $model model assets"
    "$PYTHON" "$ROOT/jarvis.py" --embedded-module scripts.prepare_phonon_assets --model "$model" 2>&1 | tee -a "$LOG"
    ;;
  piper)
    say "Checking/preparing the configured Piper runtime assets"
    "$PYTHON" "$ROOT/jarvis.py" --embedded-module scripts.prepare_piper_assets 2>&1 | tee -a "$LOG"
    ;;
  sherpa|say)
    say "Checking/preparing the configured Sherpa voice assets"
    "$PYTHON" "$ROOT/jarvis.py" --embedded-module scripts.prepare_sherpa_assets 2>&1 | tee -a "$LOG"
    ;;
  edge|kokoro|kitten|"")
    skip "No standalone model preparer is required for selected $provider provider at this stage"
    ;;
  *)
    warn "Unknown JARVIS_TTS_PROVIDER '$provider'; leaving model files unchanged"
    ;;
esac

say "Running final runtime checks"
"$PYTHON" -m py_compile "$ROOT/jarvis.py"
node --check "$ROOT/jarvis.js"
if [ -x "$WORKER_BIN" ]; then
  "$WORKER_BIN" --help >/dev/null 2>&1 || warn "Phonon worker exists but its --help probe returned non-zero"
fi
ok "Python and Node entrypoints pass syntax checks"

cat <<'EOF'
[JARVIS INSTALL] Base installation finished.
Next:
  ./jarvis setup       # configure keys and personal integrations (keeps existing data)
  ./jarvis setup voice # choose/install a voice model if one is not configured
  ./jarvis setup wake  # generate missing wake acknowledgements
  ./jarvis ui          # start JARVIS

Existing .env, WhatsApp auth/session, contacts, app data, and model directories were not deleted.
EOF
