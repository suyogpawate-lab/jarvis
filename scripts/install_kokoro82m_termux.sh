#!/data/data/com.termux/files/usr/bin/bash
# Checksum-verified Kokoro ONNX model installer for Termux.
# Existing valid files are reused. Invalid files are backed up before replacement.
set -Eeuo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEST="$ROOT/models/kokoro82m"
BASE="https://github.com/thewh1teagle/kokoro-onnx/releases/download/model-files-v1.1"
say(){ printf '[KOKORO] %s\n' "$*"; }
fail(){ printf '[KOKORO ERROR] %s\n' "$*" >&2; exit 1; }

command -v curl >/dev/null 2>&1 || fail "curl is required"
command -v sha256sum >/dev/null 2>&1 || fail "sha256sum is required (Termux package: coreutils)"
mkdir -p "$DEST"

download_verified(){
  local name="$1" sha="$2" minimum="$3"
  local target="$DEST/$name" part="$DEST/$name.part"
  if [ -s "$target" ] && [ "$(wc -c < "$target")" -ge "$minimum" ] &&
     printf '%s  %s\n' "$sha" "$target" | sha256sum -c - >/dev/null 2>&1; then
    say "Verified existing file: $name"
    return 0
  fi
  if [ -e "$target" ]; then
    local backup="$target.invalid.$(date +%Y%m%d-%H%M%S)"
    cp -p "$target" "$backup" || fail "Could not preserve invalid existing file $target"
    say "Preserved invalid prior file as $backup"
  fi
  rm -f "$part"
  say "Downloading $name"
  curl --fail --location --retry 3 --retry-delay 2 --connect-timeout 20 \
    --output "$part" "$BASE/$name"
  [ -s "$part" ] && [ "$(wc -c < "$part")" -ge "$minimum" ] || fail "Downloaded file is too small: $name"
  printf '%s  %s\n' "$sha" "$part" | sha256sum -c - >/dev/null || fail "SHA-256 verification failed: $name"
  mv -f "$part" "$target"
  say "Installed and verified $name"
}

# Approx. 390 MB of assets plus temporary download space.
available_kb="$(df -Pk "$DEST" | awk 'NR==2 {print $4}')"
if [ -n "$available_kb" ] && [ "$available_kb" -lt 460000 ]; then
  fail "At least 450 MB free space is recommended for both FP16 models and voice archives"
fi

download_verified "kokoro-v1.0.fp16.onnx" "f3a290d384fbb27966d462905c71a46cef9e5fd00516b40df32a0b4afe77ac96" 150000000
download_verified "voices-v1.0.bin" "bca610b8308e8d99f32e6fe4197e7ec01679264efed0cac9140fe9c29f1fbf7d" 25000000
download_verified "kokoro-v1.1-zh.fp16.onnx" "a628ea5d6fbde96d1a85f691a6a00847829937f9e488021ba2c5359bc6ea08b5" 150000000
download_verified "voices-v1.1-zh.bin" "14cb6186c99e4f6016871405f62046c5df863ae27465cbdc4ee08be7dd703acd" 50000000

say "All four Kokoro model/voice files are checksum-verified"
