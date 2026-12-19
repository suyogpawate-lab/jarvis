#!/usr/bin/env python3
"""Build script for generating consolidated JARVIS runtimes (Python, JS, Bash) and master launcher."""
from __future__ import annotations

import os
import shutil
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parent
DIST = ROOT / "dist"

def build_python_runtime():
    DIST.mkdir(parents=True, exist_ok=True)
    out_py = DIST / "jarvis_runtime.py"

    modules = [
        "voice/conversational_controller.py",
        "voice/full_duplex_engine.py",
        "voice/text_chunking.py",
        "voice/phonon_tts.py",
        "voice/phonon_server.py",
        "intelligence/orchestrator.py",
    ]

    content = [
        '"""Consolidated Python Runtime for JARVIS (Hybrid Architecture)."""',
        'from __future__ import annotations',
        'import os, sys, threading, time, json, queue, enum, urllib.request, urllib.error, subprocess, tempfile, fcntl, socket, pathlib',
        'from pathlib import Path',
        ''
    ]

    for mod_path in modules:
        p = ROOT / mod_path
        if p.is_file():
            text = p.read_text(encoding="utf-8")
            # Strip out local import statements that might conflict in consolidated namespace
            lines = []
            for line in text.splitlines():
                if line.startswith("from __future__") or line.startswith("from voice.") or line.startswith("from intelligence.") or line.startswith("import voice."):
                    continue
                lines.append(line)
            content.append(f"\n# --- Source: {mod_path} ---\n")
            content.extend(lines)

    out_py.write_text("\n".join(content), encoding="utf-8")
    print(f"Generated {out_py}")

def build_js_runtime():
    DIST.mkdir(parents=True, exist_ok=True)
    out_js = DIST / "jarvis_runtime.js"

    bridge_path = ROOT / "whatsapp" / "bridge.js"
    if bridge_path.is_file():
        content = [
            "/** Consolidated JS Runtime for JARVIS WhatsApp Bridge */",
            bridge_path.read_text(encoding="utf-8")
        ]
        out_js.write_text("\n".join(content), encoding="utf-8")
        print(f"Generated {out_js}")
    else:
        out_js.write_text("// No WhatsApp bridge found\n", encoding="utf-8")

def build_bash_runtime():
    DIST.mkdir(parents=True, exist_ok=True)
    out_sh = DIST / "jarvis_runtime.sh"

    script_content = """#!/usr/bin/env bash
# Consolidated JARVIS Shell Runtime Dispatcher
set -e
ACTION="${1:-start}"
shift || true

case "$ACTION" in
    start)
        echo "[JARVIS] Starting consolidated runtime services..."
        python3 -c "import voice.phonon_tts as pt; pt.warmup()" &
        echo "[JARVIS] Services started."
        ;;
    stop)
        echo "[JARVIS] Stopping services..."
        pkill -f "phonon_server" || true
        pkill -f "bridge.js" || true
        echo "[JARVIS] Stopped."
        ;;
    status)
        echo "[JARVIS] Status check:"
        pgrep -af "phonon" || echo "Phonon not running"
        pgrep -af "bridge.js" || echo "WhatsApp bridge not running"
        ;;
    *)
        echo "Usage: $0 {start|stop|status}"
        exit 1
        ;;
esac
"""
    out_sh.write_text(script_content, encoding="utf-8")
    out_sh.chmod(0o755)
    print(f"Generated {out_sh}")

def build_master_launcher():
    launcher = ROOT / "jarvis"
    content = """#!/usr/bin/env python3
""" + '"' + '"' + '"Master Launcher for JARVIS (Hybrid Consolidated Runtime)."' + '"' + '"' + """
from __future__ import annotations
import sys
import os
from pathlib import Path

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / "dist"))

def main():
    print("[JARVIS] Initializing hybrid consolidated runtime...")
    from dist.jarvis_runtime import ensure_server, warmup
    try:
        ensure_server()
        print("[JARVIS] Phonon TTS backend verified.")
    except Exception as e:
        print(f"[JARVIS Warning] Phonon backend warning: {e}")

    if len(sys.argv) > 1 and sys.argv[1] == "test":
        print("[JARVIS] Running validation tests...")
        import subprocess
        res = subprocess.run([sys.executable, "-m", "pytest", "tests/test_full_duplex.py"])
        sys.exit(res.returncode)
    else:
        print("[JARVIS] Runtime ready. Use './jarvis test' to run regression tests or invoke python3 dist/jarvis_runtime.py.")

if __name__ == "__main__":
    main()
"""
    launcher.write_text(content, encoding="utf-8")
    launcher.chmod(0o755)
    print(f"Generated master launcher {launcher}")

if __name__ == "__main__":
    build_python_runtime()
    build_js_runtime()
    build_bash_runtime()
    build_master_launcher()
    print("Build complete.")
