#!/data/data/com.termux/files/usr/bin/bash
# JARVIS all-in-one installer for Termux.
#
#   bash install.sh              install core runtime + speech engines/models + guided setup
#   bash install.sh --skip-voice skip Sherpa, Kokoro, Needle/Whistle and wake clips
#   bash install.sh --skip-phonon skip the Phonon Rust runtime/model
#   bash install.sh --with-kitten install the lightweight KittenTTS Pico ONNX backend
#   bash install.sh --skip-osint skip optional OSINT tools
#   bash install.sh --skip-setup don't launch the guided setup at the end
#
# Re-runnable: preserves .env, WhatsApp sessions, contacts, and user data.
echo "[*] Checking Device Environment..."

# Read the native Android build property
ANDROID_API_LEVEL=$(getprop ro.build.version.sdk)

if [ -n "$ANDROID_API_LEVEL" ]; then
    
    export ANDROID_API_LEVEL
    echo "[+] Found Android API Level: $ANDROID_API_LEVEL"
else
    # Fallback option if getprop fails or if you're testing inside a container
    export ANDROID_API_LEVEL=29
    echo "[-] Warning: Could not resolve Android API level natively. Using fallback API level 29."
fi

set -Eeuo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

WITH_VOICE=1
WITH_PHONON=1
WITH_KITTEN=0
WITH_OSINT=1
RUN_SETUP=1
for arg in "$@"; do
    case "$arg" in
        --with-voice) WITH_VOICE=1 ;;
        --skip-voice) WITH_VOICE=0; WITH_PHONON=0 ;;
        --with-phonon) WITH_PHONON=1 ;;
        --skip-phonon) WITH_PHONON=0 ;;
        --with-kitten) WITH_KITTEN=1 ;;
        --skip-kitten) WITH_KITTEN=0 ;;
        --skip-osint) WITH_OSINT=0 ;;
        --skip-setup) RUN_SETUP=0 ;;
        -h|--help) sed -n '2,10p' "$0"; exit 0 ;;
        *) echo "[ERROR] Unknown option: $arg"; exit 2 ;;
    esac
done

info() { printf '\n[INFO] %s\n' "$*"; }
ok()   { printf '[OK] %s\n' "$*"; }
warn() { printf '[WARN] %s\n' "$*"; }

if ! command -v pkg >/dev/null 2>&1; then
    echo "[ERROR] Termux 'pkg' was not found. Run this installer inside Termux."
    exit 1
fi

if [ "$ROOT" != "$HOME/jarvis" ]; then
    warn "JARVIS is designed to live in ~/jarvis (currently: $ROOT)."
fi

# ───────────────────────── system packages ─────────────────────────
info "Installing system packages..."
pkg update -y
pkg install -y python git curl jq tmux termux-api nodejs mpv sox espeak-ng python-onnxruntime libjpeg-turbo rust binutils python-numpy libxml2 libxslt clang make cmake portaudio
# Optional image/PDF support for local Mirage document ingestion.
pkg install -y python-pillow || warn "python-pillow unavailable; Mirage image ingestion may be disabled."
pkg install -y poppler || warn "poppler unavailable; Mirage will skip PDF page rendering."

# ───────────────────────── OCRia Nano 1.5 (optional local CPU OCR) ─────────────────────────
# LiteParse's WASM backend works with Termux Node.js and keeps its model worker
# resident inside the Knowledge Hub process. Existing OCR fallbacks remain active.
if command -v npm >/dev/null 2>&1; then
    info "Installing LiteParse WASM / OCRia Nano 1.5..."
    npm install --prefix "$ROOT/knowledge_hub" --no-save --no-package-lock @llamaindex/liteparse-wasm@2.23.3 \
        && ok "OCRia Nano 1.5 runtime installed; models download on first scanned document." \
        || warn "OCRia runtime install failed; Knowledge Hub will use its existing PDF/Tesseract fallbacks."
else
    warn "npm unavailable; OCRia Nano 1.5 was skipped."
fi

# ───────────────────────── python packages ─────────────────────────
info "Installing Python packages..."
# Network hiccups and one Android-incompatible wheel must not abort the
# entire core install before aliases and recovery guidance are configured.
PIP_FLAGS=(--retries 5 --timeout 30)
python -m pip install --upgrade "${PIP_FLAGS[@]}" pip || warn "Could not upgrade pip; continuing with the existing pip."
CORE_PIP_FAILURES=()
while IFS= read -r requirement || [ -n "$requirement" ]; do
    requirement="${requirement%%#*}"
    requirement="$(printf "%s" "$requirement" | xargs)"
    [ -z "$requirement" ] && continue
    info "Installing Python requirement: $requirement"
    if python -m pip install "${PIP_FLAGS[@]}" "$requirement"; then
        ok "Installed $requirement."
    else
        warn "Could not install $requirement; continuing with the remaining core requirements."
        CORE_PIP_FAILURES+=("$requirement")
    fi
done < requirements.txt
if [ "${#CORE_PIP_FAILURES[@]}" -gt 0 ]; then
    warn "Core Python packages needing attention: ${CORE_PIP_FAILURES[*]}"
    warn "A failed package did not stop other requirements or alias setup. Retry individual packages with: python -m pip install --retries 5 --timeout 30 PACKAGE"
fi

if [ "$WITH_OSINT" -eq 1 ]; then
    python -m pip install -r requirements-osint.txt \
        || warn "Some OSINT packages failed to install (lxml needs libxml2/libxslt, installed above)."
fi

if [ "$WITH_VOICE" -eq 1 ]; then
    pkg install -y espeak-ng \
        || warn "Could not install eSpeak NG data; local Sherpa TTS may need JARVIS_ESPEAK_DATA configured manually."
    python -m pip install -r requirements-voice.txt \
        || warn "Voice packages failed; wake-word support may be unavailable on this device."
fi

# ───────────────────────── folders ─────────────────────────
mkdir -p data logs voice/models lib/piper models/piper voice/data cache/piper cache/sherpa "$HOME/jarvis_voice/fx" "${PREFIX:-/data/data/com.termux/files/usr}/tmp"
chmod +x "$ROOT/voice-config" 2>/dev/null || true
chmod +x "$ROOT/voice/jarvis_voice/say" 2>/dev/null || true
chmod +x "$ROOT/setup" 2>/dev/null || true
SETUP_BIN_DIR="${PREFIX:-/data/data/com.termux/files/usr}/bin"
mkdir -p "$SETUP_BIN_DIR"
ln -sfn "$ROOT/setup" "$SETUP_BIN_DIR/jarvis-setup"
ok "Installed global setup command: jarvis-setup"
info "Preparing repository-local Piper assets..."
python scripts/prepare_piper_assets.py || warn "Could not migrate existing Piper assets; run python scripts/prepare_piper_assets.py to retry."
# All supported local speech engines are provisioned below in this one-pass install.
ok "Runtime and voice folders ready inside $ROOT."

# ───────────────────────── Phonon TTS (optional, local/offline) ─────────────────────────
if [ "$WITH_PHONON" -eq 1 ]; then
    info "Setting up Phonon TTS 0.9 runtime..."
    # Core install already provisions Rust/Cargo and audio tools; do not reinstall them here.
    export PATH="$HOME/.cargo/bin:$PATH"
    PHONON_VERSION="$(ptts --version 2>/dev/null || true)"
    if [[ "$PHONON_VERSION" == *"0.9.0"* ]]; then
        ok "Phonon 0.9 CLI already installed."
    else
        info "Building Phonon 0.9 with Cargo; the first build can take several minutes."
        CARGO_BUILD_JOBS=1 CARGO_PROFILE_RELEASE_DEBUG=0 cargo install ptts --version 0.9.0 --locked --features cli \
            || warn "Could not build Phonon 0.9. Retry: cargo install ptts --version 0.9.0 --locked --features cli"
    fi
    # Do not fetch both checkpoints during the base install. The voice setup
    # downloads/imports only the model the user selects.
    if [ -z "${JARVIS_PHONON_ARCHIVE:-}" ] && [ -f "$ROOT/models.zip" ]; then
        export JARVIS_PHONON_ARCHIVE="$ROOT/models.zip"
    fi
    info "Phonon runtime ready; run jarvis-setup voice to install only the selected model."
    # Build the persistent worker once during installation, not on first speech.
    if command -v cargo >/dev/null 2>&1 && [ -f "$ROOT/voice/phonon_worker/Cargo.toml" ]; then
        info "Building JARVIS persistent Phonon 0.9 worker..."
        CARGO_HTTP_TIMEOUT=180 CARGO_HTTP_LOW_SPEED_LIMIT=1 CARGO_NET_RETRY=3 \
            CARGO_BUILD_JOBS=1 CARGO_PROFILE_RELEASE_DEBUG=0 cargo build --release --manifest-path "$ROOT/voice/phonon_worker/Cargo.toml" \
            && ok "Phonon 0.9 worker built; JARVIS can preload either compact model." \
            || warn "Phonon worker build failed; JARVIS will retry during startup."
    fi
    ok "Phonon setup section complete. Select 4.5M or 6.8M with: jarvis-setup voice"
fi

# ───────────────────────── complete voice asset installation ─────────────────────────
if [ "$WITH_VOICE" -eq 1 ]; then
    info "Installing local speech runtimes (Sherpa-ONNX, soundfile, microphone dependencies)..."
    python -m pip install "${PIP_FLAGS[@]}" -r requirements-sherpa.txt \
        || warn "Sherpa Python runtime could not be installed on this Termux/Python build."
    python -m pip install "${PIP_FLAGS[@]}" -r requirements-voice.txt \
        || warn "Optional microphone/wake packages failed; text and TTS remain available."

    info "Downloading both local Sherpa voices (Alan + Bryce)..."
    python scripts/prepare_sherpa_assets.py \
        || warn "Sherpa voice assets incomplete. Retry: python scripts/prepare_sherpa_assets.py"

    info "Downloading and checksum-verifying Kokoro FP16 + 54 voices..."
    bash scripts/install_kokoro82m_termux.sh \
        || warn "Kokoro assets incomplete. Retry: bash scripts/install_kokoro82m_termux.sh"

    info "Installing Needle ARM64 runtime + Whistle speech model..."
    python -m pip install "${PIP_FLAGS[@]}" --upgrade cactus-needle \
        || warn "cactus-needle could not be installed."
    mkdir -p "$ROOT/android-arm64"
    if command -v needle >/dev/null 2>&1; then
        needle download android-arm64 --out "$ROOT" \
            || warn "Needle ARM64 runtime download failed."
        needle download whistle --out "$ROOT" \
            || warn "Whistle speech model download failed."
    else
        warn "Needle CLI missing; retry after installing cactus-needle: needle download android-arm64 --out \"$ROOT\" && needle download whistle --out \"$ROOT\""
    fi
    if [ -f "$ROOT/android-arm64/libneedle.a" ] && command -v clang++ >/dev/null 2>&1; then
        clang++ -shared -o "$ROOT/libneedle.so" \
            -Wl,--whole-archive "$ROOT/android-arm64/libneedle.a" \
            -Wl,--no-whole-archive \
            || warn "Optional libneedle.so build failed; the executable STT path may still work."
    fi

    info "Generating the 25 prerecorded wake acknowledgements..."
    python scripts/generate_wake_responses.py \
        || warn "Wake acknowledgements were not generated; run jarvis-setup wake later."
fi

# ───────────────────────── KittenTTS Pico (optional local ONNX voice) ─────────────────────────
if [ "$WITH_KITTEN" -eq 1 ]; then
    info "Installing the lightweight KittenTTS Pico ONNX backend..."
    bash "$ROOT/scripts/install_kitten_tts.sh" \
        || warn "KittenTTS setup did not complete. Retry: bash scripts/install_kitten_tts.sh"
fi

# ───────────────────────── installed apps index ─────────────────────────
info "Capturing installed apps (data/installed_apps.json)..."
pkg install -y aapt >/dev/null 2>&1 || warn "aapt unavailable; app names will be derived from package IDs."
python scripts/capture_apps.py || warn "Could not capture installed apps. Retry: python scripts/capture_apps.py"

# ───────────────────────── shell aliases ─────────────────────────
info "Configuring JARVIS shell aliases..."
BASHRC="$HOME/.bashrc"
ALIAS_START="# >>> JARVIS aliases (managed by install.sh) >>>"
ALIAS_END="# <<< JARVIS aliases (managed by install.sh) <<<"
# Refresh only the installer-managed block, preserving all unrelated shell config.
mkdir -p "$(dirname "$BASHRC")"
touch "$BASHRC"
ALIAS_TMP="$(mktemp "${BASHRC}.jarvis.XXXXXX")"
awk -v start="$ALIAS_START" -v end="$ALIAS_END" '
    $0 == start { inside=1; found_start=1; next }
    $0 == end { inside=0; found_end=1; next }
    !inside { print }
    END { if (inside || (found_start && !found_end)) exit 2 }
' "$BASHRC" > "$ALIAS_TMP" || {
    rm -f "$ALIAS_TMP"
    warn "Could not safely refresh the managed alias block; leaving $BASHRC unchanged."
    exit 1
}
cat >> "$ALIAS_TMP" <<EOF

$ALIAS_START
alias jarvis='python "$ROOT/jarvis.py" --embedded-module jarvis_ui'
alias jarvis-cli='python "$ROOT/jarvis.py"'
alias jarvis-float='JARVIS_FLOAT_MODE=1 python "$ROOT/jarvis.py"'
alias wa='nohup node "$ROOT/jarvis.js" >> "$ROOT/data/whatsapp_bridge.log" 2>&1 &'
alias omni='mkdir -p "$ROOT/data" && nohup omniroute --no-open >> "$ROOT/data/omniroute.log" 2>&1 &'
alias rag='nohup python "$ROOT/jarvis.py" --embedded-module knowledge_hub.app >> "$ROOT/data/knowledge_hub.log" 2>&1 &'
$ALIAS_END
EOF
# Rewrite the existing file in place to preserve its permissions and ownership.
cat "$ALIAS_TMP" > "$BASHRC"
rm -f "$ALIAS_TMP"
ok "Refreshed JARVIS aliases in $BASHRC."
# This loads aliases in the installer's shell. A child script cannot modify
# its parent interactive shell, so users may need to run: source ~/.bashrc
if [ -r "$BASHRC" ]; then
    # shellcheck disable=SC1090
    source "$BASHRC"
fi

# ───────────────────────── WhatsApp bridge ─────────────────────────
info "Installing WhatsApp bridge packages..."
if [ -d whatsapp/node_modules/@whiskeysockets/baileys ] && [ -d whatsapp/node_modules/qrcode-terminal ]; then
    ok "WhatsApp packages already present."
else
    (
        cd whatsapp
        if [ -f package-lock.json ]; then
            npm ci --omit=dev || npm install --omit=dev
        else
            npm install --omit=dev
        fi
    ) || warn "WhatsApp packages failed to install. Retry: cd whatsapp && npm install"
fi

# ───────────────────────── OmniRoute (optional model router) ─────────────────────────
info "Setting up OmniRoute..."
if command -v omniroute >/dev/null 2>&1; then
    ok "OmniRoute already installed."
else
    npm install -g omniroute || warn "OmniRoute install failed; JARVIS still works with Groq keys."
fi
if command -v omniroute >/dev/null 2>&1; then
    mkdir -p "$ROOT/data"
    nohup omniroute --no-open >> "$ROOT/data/omniroute.log" 2>&1 &
    ok "OmniRoute launch requested."
fi

# ───────────────────────── sqlmap (core runtime only) ─────────────────────────
info "Setting up sqlmap core files..."
SQLMAP_DIR="$ROOT/security/sqlmap-dev"
SQLMAP_SPARSE_PATHS=(/sqlmap.py /LICENSE /lib/ /plugins/ /data/ /thirdparty/ /tamper/)
if git -C "$SQLMAP_DIR" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    git -C "$SQLMAP_DIR" pull --ff-only || warn "sqlmap update failed; keeping the existing checkout."
    git -C "$SQLMAP_DIR" sparse-checkout set --no-cone "${SQLMAP_SPARSE_PATHS[@]}" \
        || warn "Could not refresh sqlmap's core-only sparse checkout."
elif [ -e "$SQLMAP_DIR" ]; then
    warn "$SQLMAP_DIR exists but is not a Git checkout; leaving it untouched."
else
    mkdir -p "$(dirname "$SQLMAP_DIR")"
    if git clone --depth 1 --filter=blob:none --sparse \
        https://github.com/sqlmapproject/sqlmap.git "$SQLMAP_DIR"; then
        git -C "$SQLMAP_DIR" sparse-checkout set --no-cone "${SQLMAP_SPARSE_PATHS[@]}" \
            || warn "sqlmap cloned, but core-only sparse checkout failed."
        ok "sqlmap core runtime installed at security/sqlmap-dev."
    else
        warn "Could not fetch sqlmap. Retry: bash install.sh --skip-setup"
    fi
fi

# ───────────────────────── OSINT tools ─────────────────────────
if [ "$WITH_OSINT" -eq 1 ]; then
    info "Fetching OSINT tools..."
    mkdir -p osint/data
    clone_tool() {
        local name="$1" url="$2"
        if [ -d "osint/data/$name" ]; then
            ok "$name already present."
        else
            git clone --depth 1 "$url" "osint/data/$name" || warn "Could not clone $name."
        fi
    }
    clone_tool sigit  https://github.com/orthodoxenthusiastic/SIGIT.git
    clone_tool x-osint https://github.com/TermuxHackz/X-osint.git
fi

# ───────────────────────── report ─────────────────────────
info "Checking optional components..."
if curl -fsS http://127.0.0.1:20128/v1/models >/dev/null 2>&1; then
    ok "OmniRoute is responding on port 20128."
else
    warn "OmniRoute is not responding on port 20128 (optional)."
fi
warn "For notifications, contacts and battery info install the 'Termux:API' app (F-Droid) and grant it permissions."

# ───────────────────────── guided setup ─────────────────────────
if [ "$RUN_SETUP" -eq 1 ] && [ -t 0 ]; then
    info "Starting guided setup (API keys, Gmail, WhatsApp, contacts, speech output)..."
    jarvis-setup
else
    info "Install finished. Run the guided setup with:  jarvis-setup"
fi

echo
ok "Done. Start JARVIS with:  python jarvis.py --embedded-module jarvis_ui"
