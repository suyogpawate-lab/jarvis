#!/data/data/com.termux/files/usr/bin/bash
# JARVIS Consolidated Shell Operations & Dispatcher (jarvis.sh)
set -e

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

ACTION="${1:-start}"
shift || true

PYTHON_BIN="python3"
NODE_BIN="node"
LOGS_DIR="$ROOT/logs"
mkdir -p "$LOGS_DIR"

case "$ACTION" in
    start)
        echo "[JARVIS] Starting all JARVIS services..."

        # 1. Warm up / start Phonon TTS server
        if ! pgrep -f "phonon_server" >/dev/null 2>&1; then
            nohup "$PYTHON_BIN" -c "from jarvis import warmup; warmup()" > "$LOGS_DIR/phonon_server.log" 2>&1 &
            PHONON_PID=$!
            sleep 0.5
            if kill -0 "$PHONON_PID" 2>/dev/null; then
                echo "[JARVIS] Phonon bootstrap completed (PID $PHONON_PID)."
            else
                echo "[JARVIS] Phonon bootstrap failed; inspect $LOGS_DIR/phonon_server.log." >&2
                exit 1
            fi
        else
            echo "[JARVIS] Phonon TTS server already running."
        fi

        # 2. Start WhatsApp bridge (jarvis.js)
        if ! pgrep -f "jarvis.js" >/dev/null 2>&1; then
            nohup "$NODE_BIN" "$ROOT/jarvis.js" > "$LOGS_DIR/whatsapp_bridge.log" 2>&1 &
            echo "[JARVIS] WhatsApp bridge started."
        else
            echo "[JARVIS] WhatsApp bridge already running."
        fi

        # 3. Start OmniRoute daemon if available
        if command -v omniroute >/dev/null 2>&1 && ! pgrep -f "omniroute" >/dev/null 2>&1; then
            nohup omniroute --no-open > "$LOGS_DIR/omniroute.log" 2>&1 &
            echo "[JARVIS] OmniRoute daemon started."
        fi

        echo "[JARVIS] All background services initiated."
        ;;
    stop)
        echo "[JARVIS] Stopping all JARVIS background services..."
        pkill -f "phonon_server" || true
        pkill -f "jarvis.js" || true
        pkill -f "bridge.js" || true
        pkill -f "omniroute" || true
        echo "[JARVIS] All services stopped."
        ;;
    status)
        echo "[JARVIS] Service Status Check:"
        echo -n " - Phonon TTS Server: "
        if pgrep -f "phonon_server" >/dev/null 2>&1; then echo "RUNNING"; else echo "STOPPED"; fi
        echo -n " - WhatsApp Bridge (jarvis.js): "
        if pgrep -f "jarvis.js" >/dev/null 2>&1; then echo "RUNNING"; else echo "STOPPED"; fi
        echo -n " - OmniRoute Daemon: "
        if pgrep -f "omniroute" >/dev/null 2>&1; then echo "RUNNING"; else echo "STOPPED"; fi
        ;;
    test)
        echo "[JARVIS] Running test suite..."
        exec "$PYTHON_BIN" -m pytest
        ;;
    *)
        echo "Usage: ./jarvis.sh {start|stop|status|test}"
        exit 1
        ;;
esac
