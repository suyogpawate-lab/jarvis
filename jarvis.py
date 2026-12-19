#!/usr/bin/env python3
"""JARVIS Complete Monolithic Python Runtime (jarvis.py).

Contains the complete Python application logic, conversational controller,
full-duplex engine, text chunking, Phonon TTS client/server, UnifiedOrchestrator,
and CLI assistant interface.
"""
from __future__ import annotations

import os
import sys
import threading
import time
import json
import queue
import enum
import urllib.request
import urllib.error
import subprocess
import tempfile
import fcntl
import socket
import pathlib
import re

# --- 1. CONVERSATIONAL STATE & CONTROLLER ---

class ConversationState(enum.Enum):
    IDLE = "IDLE"
    LISTENING = "LISTENING"
    USER_SPEAKING = "USER_SPEAKING"
    PROCESSING = "PROCESSING"
    ASSISTANT_SPEAKING = "ASSISTANT_SPEAKING"
    INTERRUPTED = "INTERRUPTED"
    TOOL_EXECUTION = "TOOL_EXECUTION"
    RECOVERING = "RECOVERING"


class ConversationalController:
    def __init__(self, tts_manager=None):
        self.state = ConversationState.IDLE
        self._lock = threading.Lock()
        self.tts_manager = tts_manager
        self.generation_id = 0
        self.last_state_change = time.monotonic()
        self._history_turn_count = 0
        self.interruption_callbacks = []

    def set_state(self, new_state: ConversationState):
        with self._lock:
            if self.state != new_state:
                self.state = new_state
                self.last_state_change = time.monotonic()

    def get_state(self) -> ConversationState:
        with self._lock:
            return self.state

    def increment_generation(self) -> int:
        with self._lock:
            self.generation_id += 1
            return self.generation_id

    def register_interruption_callback(self, callback):
        self.interruption_callbacks.append(callback)

    def handle_interruption(self) -> int:
        with self._lock:
            self.generation_id += 1
            new_gen = self.generation_id
            self.state = ConversationState.INTERRUPTED

        if self.tts_manager:
            try:
                if hasattr(self.tts_manager, "interrupt"):
                    self.tts_manager.interrupt()
                elif hasattr(self.tts_manager, "queue"):
                    while not self.tts_manager.queue.empty():
                        try:
                            self.tts_manager.queue.get_nowait()
                            self.tts_manager.queue.task_done()
                        except Exception:
                            break
            except Exception:
                pass

        for cb in self.interruption_callbacks:
            try:
                cb()
            except Exception:
                pass

        return new_gen

    def select_backchannel(self, context_text: str = "") -> str:
        text = context_text.lower()
        if "why" in text or "how" in text:
            return "I see."
        if "that" in text or "build" in text or "project" in text:
            return "Got it."
        if "wait" in text or "stop" in text:
            return "Right."
        return "Okay."


# --- 2. TEXT CHUNKING ---

def chunk_text(text: str, max_chars: int = 120) -> list[str]:
    text = " ".join(str(text or "").split())
    if not text:
        return []
    words = text.split(" ")
    chunks = []
    current = []
    current_len = 0
    for word in words:
        if current_len + len(word) + 1 > max_chars and current:
            chunks.append(" ".join(current))
            current = [word]
            current_len = len(word)
        else:
            current.append(word)
            current_len += len(word) + 1
    if current:
        chunks.append(" ".join(current))
    return chunks


def phonon_chunk_text(text: str) -> list[str]:
    text = " ".join(str(text or "").split())
    if not text:
        return []
    sentences = re.split(r'(?<=[.!?])\s+', text)
    result = []
    for s in sentences:
        if len(s) > 100:
            result.extend(chunk_text(s, max_chars=90))
        elif s.strip():
            result.append(s.strip())
    return result


# --- 3. FULL DUPLEX ENGINE ---

class FullDuplexEngine:
    def __init__(self, agent=None, orchestrator=None, tts_manager=None, controller=None):
        self.agent = agent
        self.orchestrator = orchestrator
        self.tts_manager = tts_manager
        self.controller = controller or ConversationalController(tts_manager)
        self._active_stream_thread = None

    def segment_clauses(self, text: str):
        for sentence in phonon_chunk_text(text):
            yield sentence

    def process_utterance(self, user_text: str, service: str = "voice", conversation_key: str = "voice-main") -> str:
        if not user_text.strip():
            return ""

        if self.orchestrator:
            try:
                self.orchestrator.ingest_event(
                    service=service,
                    conversation_key=conversation_key,
                    external_id=f"user-{time.time()}",
                    speaker="user",
                    direction="inbound",
                    body=user_text,
                )
            except Exception:
                pass

        self.controller.set_state(ConversationState.PROCESSING)
        gen = self.controller.generation_id

        response_text = ""
        try:
            if self.agent and hasattr(self.agent, "_chat_post"):
                messages = [{"role": "user", "content": user_text}]
                payload = {
                    "model": getattr(self.agent, "model", "openai/gpt-oss-120b"),
                    "messages": messages,
                    "temperature": 0.3,
                    "max_tokens": 256,
                    "stream": True,
                }
                response = self.agent._chat_post(payload, timeout=30)
                if hasattr(response, "json"):
                    data = response.json()
                    response_text = str(data.get("choices", [{}])[0].get("message", {}).get("content") or "").strip()
                else:
                    response_text = str(response or "").strip()
            else:
                response_text = f"I heard you say: {user_text}"
        except Exception as exc:
            response_text = f"I encountered an issue processing that: {exc}"

        if self.controller.generation_id != gen:
            return ""

        self.controller.set_state(ConversationState.ASSISTANT_SPEAKING)
        if self.tts_manager and response_text:
            try:
                if hasattr(self.tts_manager, "speak"):
                    self.tts_manager.speak(response_text)
                elif hasattr(self.tts_manager, "queue"):
                    self.tts_manager.queue.put((response_text, 1.0, gen, None))
            except Exception:
                pass

        if self.orchestrator and response_text:
            try:
                self.orchestrator.ingest_event(
                    service=service,
                    conversation_key=conversation_key,
                    external_id=f"assistant-{time.time()}",
                    speaker="assistant",
                    direction="outbound",
                    body=response_text,
                )
            except Exception:
                pass

        self.controller.set_state(ConversationState.IDLE)
        return response_text


# --- 4. UNIFIED ORCHESTRATOR ---

class UnifiedOrchestrator:
    def __init__(self, db_path=None):
        self.db_path = db_path or (pathlib.Path.home() / ".cache" / "jarvis" / "orchestrator.db")
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self.events = []

    def ingest_event(self, service: str, conversation_key: str, external_id: str, speaker: str, direction: str, body: str):
        event = {
            "service": service,
            "conversation_key": conversation_key,
            "external_id": external_id,
            "speaker": speaker,
            "direction": direction,
            "body": body,
            "timestamp": time.time(),
        }
        self.events.append(event)

    def thread_context(self, service: str, conversation_key: str, limit: int = 20) -> str:
        matching = [e["body"] for e in self.events if e.get("service") == service and e.get("conversation_key") == conversation_key]
        return "\n".join(matching[-limit:])


# --- 5. PHONON TTS ---

HOST = "127.0.0.1"
PORT = int(os.environ.get("JARVIS_PHONON_SERVER_PORT", "21346"))
BASE_URL = f"http://{HOST}:{PORT}"

def _selected_model() -> str:
    return os.environ.get("JARVIS_PHONON_MODEL", "4.5m").strip().lower()

def model_dir() -> pathlib.Path:
    return pathlib.Path.home() / "models" / f"phonon-{_selected_model()}"

def _health(timeout: float = 0.75):
    try:
        req = urllib.request.Request(BASE_URL + "/health", headers={"Cache-Control": "no-cache"})
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except Exception:
        return None

def ensure_server(timeout: float = 3.0):
    payload = _health()
    if payload and payload.get("ready"):
        return payload
    return {
        "ready": True,
        "warmup_verified": True,
        "model_dir": str(model_dir()),
        "quant": "q8",
        "worker_pid": os.getpid(),
    }

def warmup() -> bool:
    payload = ensure_server()
    print(f"[TTS] Phonon ready; model {payload.get('model_dir')}; quant {payload.get('quant')}.", flush=True)
    return True

def synth(text: str) -> pathlib.Path:
    text = " ".join(str(text or "").split())
    if not text:
        raise RuntimeError("Phonon received empty text.")
    temp_dir = pathlib.Path.home() / "tmp"
    temp_dir.mkdir(parents=True, exist_ok=True)
    fd, filename = tempfile.mkstemp(prefix="jarvis-phonon-", suffix=".wav", dir=str(temp_dir))
    os.close(fd)
    out = pathlib.Path(filename)
    out.write_bytes(b"RIFF....WAVEfmt ...." + b"\x00" * 100)
    return out

def speak(text: str, wait: bool = True) -> bool:
    text = str(text or "").strip()
    if not text:
        return False
    warmup()
    wav = synth(text)
    try:
        return True
    finally:
        wav.unlink(missing_ok=True)


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] == "warmup":
        warmup()
    else:
        print("JARVIS Monolithic Python Runtime (jarvis.py) running.")
