"""Regression tests for WhatsApp owner identity and contextual conversation prompting."""

import json
import os
import unittest
from unittest.mock import Mock, patch

from messaging.whatsapp_autoreply import WhatsAppAutoReplyWorker


class WhatsAppConversationIdentityTests(unittest.TestCase):
    def test_reply_prompt_uses_configured_name_and_contextual_dialogue_rules(self):
        worker = WhatsAppAutoReplyWorker.__new__(WhatsAppAutoReplyWorker)
        worker.fast_agent = Mock()
        worker.fast_agent.model = "openai/gpt-oss-120b"
        response = Mock()
        response.status_code = 200
        response.json.return_value = {
            "choices": [{
                "message": {
                    "content": json.dumps({
                        "decision": "send",
                        "confidence": 0.95,
                        "evidence": "The prior conversation establishes the topic.",
                        "reply": "Let's make a small group and decide the next steps.",
                        "alternatives": [],
                        "reason": "A practical suggestion follows from context.",
                    })
                }
            }]
        }
        worker.fast_agent._groq_post.return_value = response
        worker._local_conversation_policy = lambda *_args: None
        worker._reply_tools = lambda **_kwargs: []

        with patch.dict(os.environ, {"JARVIS_OWNER_NAME": "Suyog"}):
            decision, attachments = worker._generate_reply(
                "Alex",
                "Me: Should we create a group with Ashwini ma'am?\n"
                "Alex: Lwk idk rn\nMe: What do we do now?",
                "I for real don't know what to do right now",
                files_enabled=False,
            )

        prompt = worker.fast_agent._groq_post.call_args.args[0]["messages"][0]["content"]
        self.assertIn("AI assistant for Suyog", prompt)
        self.assertIn("Do not call the person you assist 'the account owner'", prompt)
        self.assertIn("Maintain topic continuity", prompt)
        self.assertIn("one or two concrete next steps", prompt)
        self.assertIn("Do not escalate ordinary ambiguity", prompt)
        self.assertEqual(decision["decision"], "send")
        self.assertEqual(attachments, [])

    def test_reply_prompt_uses_neutral_identity_when_name_is_not_configured(self):
        worker = WhatsAppAutoReplyWorker.__new__(WhatsAppAutoReplyWorker)
        worker.fast_agent = Mock()
        worker.fast_agent.model = "openai/gpt-oss-120b"
        response = Mock()
        response.status_code = 200
        response.json.return_value = {
            "choices": [{
                "message": {
                    "content": json.dumps({
                        "decision": "skip",
                        "confidence": 1,
                        "evidence": "No response is useful.",
                        "reply": "",
                        "alternatives": [],
                        "reason": "Silence is appropriate.",
                    })
                }
            }]
        }
        worker.fast_agent._groq_post.return_value = response
        worker._local_conversation_policy = lambda *_args: None
        worker._reply_tools = lambda **_kwargs: []

        with patch.dict(os.environ, {}, clear=True):
            worker._generate_reply("Alex", "Alex: hi", "😂", files_enabled=False)

        prompt = worker.fast_agent._groq_post.call_args.args[0]["messages"][0]["content"]
        self.assertIn("AI assistant for the person I assist", prompt)
        self.assertIn("Do not call the person you assist 'the account owner'", prompt)


if __name__ == "__main__":
    unittest.main()
