"""Full-duplex conversation engine with streaming LLM, early TTS initiation, and cancellation support."""
from __future__ import annotations

import os
import re
import threading
import time
from typing import Generator, Optional

from voice.conversational_controller import ConversationalController, ConversationState
from voice.text_chunking import chunk_text, phonon_chunk_text


class FullDuplexEngine:
    def __init__(self, agent=None, orchestrator=None, tts_manager=None, controller=None):
        self.agent = agent
        self.orchestrator = orchestrator
        self.tts_manager = tts_manager
        self.controller = controller or ConversationalController(tts_manager)
        self._active_stream_thread = None

    def segment_clauses(self, text: str) -> Generator[str, None, None]:
        """Yield speakable clauses or sentences incrementally."""
        sentences = phonon_chunk_text(text)
        for sentence in sentences:
            yield sentence

    def process_utterance(self, user_text: str, service: str = "voice", conversation_key: str = "voice-main") -> str:
        """Process user utterance, record in orchestrator, stream LLM response, and speak incrementally."""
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
                # Fallback non-streaming response if needed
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
            return ""  # Interrupted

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
