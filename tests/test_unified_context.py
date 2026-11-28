import tempfile
import unittest
from pathlib import Path

from intelligence.unified_context import UnifiedContext


class UnifiedContextTests(unittest.TestCase):
    def test_records_are_idempotent_and_ordered_per_conversation(self):
        with tempfile.TemporaryDirectory() as tmp:
            store = UnifiedContext(Path(tmp) / "context.db")
            self.assertTrue(store.record("whatsapp", "group@g.us", "Alex", "incoming", "hello", "m1"))
            self.assertFalse(store.record("whatsapp", "group@g.us", "Alex", "incoming", "hello", "m1"))
            store.record("whatsapp", "group@g.us", "JARVIS", "outgoing", "useful reply", "m2")
            rows = store.recent("group@g.us")
            self.assertEqual([row["speaker"] for row in rows], ["Alex", "JARVIS"])

    def test_conversations_are_partitioned_by_key(self):
        with tempfile.TemporaryDirectory() as tmp:
            store = UnifiedContext(Path(tmp) / "context.db")
            store.record("whatsapp", "private-a", "Alex", "incoming", "private detail", "a1")
            store.record("whatsapp", "group-b", "Mira", "incoming", "group discussion", "b1")
            self.assertIn("private detail", store.format_conversation("private-a"))
            self.assertNotIn("private detail", store.format_conversation("group-b"))


if __name__ == "__main__":
    unittest.main()
