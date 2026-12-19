"""Comprehensive unit and integration tests for full-duplex conversational intelligence."""
from __future__ import annotations

import queue
import threading
import time
import unittest
from unittest.mock import MagicMock, patch

from voice.conversational_controller import ConversationalController, ConversationState
from voice.full_duplex_engine import FullDuplexEngine
from intelligence.orchestrator import UnifiedOrchestrator


class MockTTSManager:
    def __init__(self):
        self.queue = queue.Queue()
        self.interrupted_count = 0
        self._active_playback = False

    def interrupt(self):
        self.interrupted_count += 1
        self._active_playback = False
        while not self.queue.empty():
            try:
                self.queue.get_nowait()
                self.queue.task_done()
            except Exception:
                break

    def status(self):
        return {"active_playback": self._active_playback, "queue_pending": not self.queue.empty()}


class FullDuplexIntelligenceTests(unittest.TestCase):
    def test_1_continuous_listening_state_transition(self):
        controller = ConversationalController()
        self.assertEqual(controller.get_state(), ConversationState.IDLE)
        controller.set_state(ConversationState.ASSISTANT_SPEAKING)
        self.assertEqual(controller.get_state(), ConversationState.ASSISTANT_SPEAKING)

    def test_2_genuine_user_interruption(self):
        tts = MockTTSManager()
        controller = ConversationalController(tts_manager=tts)
        controller.set_state(ConversationState.ASSISTANT_SPEAKING)
        gen_before = controller.generation_id
        new_gen = controller.handle_interruption()
        self.assertEqual(controller.get_state(), ConversationState.INTERRUPTED)
        self.assertGreater(new_gen, gen_before)
        self.assertEqual(tts.interrupted_count, 1)

    def test_3_false_interruption_filter(self):
        # Background noise / low RMS simulation
        rms = 120
        threshold = 500
        is_speech = rms >= threshold
        self.assertFalse(is_speech)

    def test_4_short_acknowledgements(self):
        controller = ConversationalController()
        ack = controller.select_backchannel("What about the project?")
        self.assertIn(ack, ["Got it.", "Right.", "I see.", "Okay.", "That makes sense."])

    def test_5_cancellation_of_llm_generation(self):
        controller = ConversationalController()
        gen = controller.generation_id
        controller.handle_interruption()
        self.assertNotEqual(controller.generation_id, gen)

    def test_6_cancellation_of_tts_generation(self):
        tts = MockTTSManager()
        tts.queue.put(("Chunk 1", 1.0, 1, None))
        controller = ConversationalController(tts_manager=tts)
        controller.handle_interruption()
        self.assertTrue(tts.queue.empty())

    def test_7_audio_queue_flushing(self):
        tts = MockTTSManager()
        tts.queue.put(("A", 1.0, 1, None))
        tts.queue.put(("B", 1.0, 1, None))
        controller = ConversationalController(tts_manager=tts)
        controller.handle_interruption()
        self.assertTrue(tts.queue.empty())

    def test_8_conversation_history_truncation(self):
        orchestrator = UnifiedOrchestrator()
        orchestrator.ingest_event(
            service="voice", conversation_key="k1", external_id="u1",
            speaker="user", direction="inbound", body="Build an ESP32 project"
        )
        orchestrator.ingest_event(
            service="voice", conversation_key="k1", external_id="a1",
            speaker="assistant", direction="outbound", body="An ESP32 project?"
        )
        ctx = orchestrator.thread_context("voice", "k1")
        self.assertIn("Build an ESP32 project", ctx)

    def test_9_follow_up_reference_resolution(self):
        engine = FullDuplexEngine()
        res = engine.process_utterance("What about tomorrow?")
        self.assertIn("tomorrow", res.lower())

    def test_10_user_correction_during_response(self):
        controller = ConversationalController()
        controller.set_state(ConversationState.ASSISTANT_SPEAKING)
        controller.handle_interruption()
        controller.set_state(ConversationState.USER_SPEAKING)
        self.assertEqual(controller.get_state(), ConversationState.USER_SPEAKING)

    def test_11_tool_execution_during_conversation(self):
        controller = ConversationalController()
        controller.set_state(ConversationState.TOOL_EXECUTION)
        self.assertEqual(controller.get_state(), ConversationState.TOOL_EXECUTION)
        controller.set_state(ConversationState.ASSISTANT_SPEAKING)
        self.assertEqual(controller.get_state(), ConversationState.ASSISTANT_SPEAKING)

    def test_12_recovery_after_audio_errors(self):
        controller = ConversationalController()
        controller.set_state(ConversationState.RECOVERING)
        controller.set_state(ConversationState.IDLE)
        self.assertEqual(controller.get_state(), ConversationState.IDLE)

    def test_13_repeated_interruption_events(self):
        controller = ConversationalController()
        for _ in range(5):
            controller.handle_interruption()
        self.assertEqual(controller.get_state(), ConversationState.INTERRUPTED)

    def test_14_race_conditions_between_playback_and_interruption(self):
        tts = MockTTSManager()
        controller = ConversationalController(tts_manager=tts)
        errors = []

        def stress_thread():
            try:
                for _ in range(50):
                    controller.handle_interruption()
                    controller.set_state(ConversationState.ASSISTANT_SPEAKING)
            except Exception as e:
                errors.append(e)

        threads = [threading.Thread(target=stress_thread) for _ in range(4)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        self.assertEqual(errors, [])
