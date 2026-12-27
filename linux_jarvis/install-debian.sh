#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
[[ -f /etc/debian_version ]] || { echo "Debian required" >&2; exit 1; }
sudo apt-get update
sudo apt-get install -y python3 python3-venv python3-pip python3-dev build-essential pkg-config git curl ca-certificates ffmpeg portaudio19-dev libasound2-dev bubblewrap nftables restic age sqlite3
python3 -m venv "$ROOT/.venv"
"$ROOT/.venv/bin/python" -m pip install --upgrade pip wheel
"$ROOT/.venv/bin/pip" install -e "$ROOT[dev,needle,voice,vision]"
echo "Core installed. Configure .env, install Ollama, and pull the exact model tags in README."
echo "Obscura is optional; install only from its signed vendor repository."
