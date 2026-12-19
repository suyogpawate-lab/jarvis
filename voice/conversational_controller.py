"""Conversational state machine and controller for JARVIS full-duplex voice interface."""
from __future__ import annotations

import enum
import threading
import time
from typing import Callable, Optional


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

    def register_interruption_callback(self, callback: Callable[[], None]):
        self.interruption_callbacks.append(callback)

    def handle_interruption(self) -> int:
        """Triggered upon barge-in: stop playback, increment gen, notify callbacks."""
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

    def select_backchannel(self, context_text: str = "") -> Optional[str]:
        """Select a natural, context-aware backchannel."""
        text = context_text.lower()
        if "why" in text or "how" in text:
            return "I see."
        if "that" in text or "build" in text or "project" in text:
            return "Got it."
        if "wait" in text or "stop" in text:
            return "Right."
        return "Okay."
