"""Shared, local context for JARVIS-connected services.

Conversation records are partitioned by a stable conversation key. This module
never merges private chats into group transcripts; only owner-approved durable
memory is shared as cross-service context.
"""
import os
import sqlite3
import threading
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DB_PATH = Path(os.getenv("JARVIS_UNIFIED_CONTEXT_DB", str(ROOT / "data" / "unified_context.db")))
_LOCK = threading.RLock()


class UnifiedContext:
    def __init__(self, db_path=None):
        self.db_path = Path(db_path) if db_path else DB_PATH
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        with _LOCK, self._connect() as db:
            db.execute("""
                CREATE TABLE IF NOT EXISTS events (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    service TEXT NOT NULL,
                    conversation_key TEXT NOT NULL,
                    external_id TEXT,
                    speaker TEXT NOT NULL,
                    direction TEXT NOT NULL,
                    body TEXT NOT NULL,
                    created_at REAL NOT NULL,
                    UNIQUE(service, external_id)
                )
            """)
            db.execute("CREATE INDEX IF NOT EXISTS idx_events_conversation ON events(conversation_key, created_at)")
            db.execute("CREATE INDEX IF NOT EXISTS idx_events_created ON events(created_at)")

    def _connect(self):
        db = sqlite3.connect(str(self.db_path), timeout=10)
        db.row_factory = sqlite3.Row
        return db

    def record(self, service, conversation_key, speaker, direction, body, external_id=None):
        service = str(service or "").strip().lower()
        key = str(conversation_key or "").strip()
        body = str(body or "").strip()
        if not service or not key or not body:
            return False
        with _LOCK, self._connect() as db:
            cursor = db.execute(
                """INSERT OR IGNORE INTO events
                   (service, conversation_key, external_id, speaker, direction, body, created_at)
                   VALUES (?, ?, ?, ?, ?, ?, ?)""",
                (service, key, str(external_id) if external_id else None,
                 str(speaker or "Unknown")[:120], str(direction or "incoming"),
                 body[:12000], time.time()),
            )
            inserted = cursor.rowcount > 0
        return inserted

    def recent(self, conversation_key, limit=30):
        with _LOCK, self._connect() as db:
            rows = db.execute(
                """SELECT service, speaker, direction, body, created_at
                   FROM events WHERE conversation_key=?
                   ORDER BY created_at DESC LIMIT ?""",
                (str(conversation_key), max(1, min(int(limit), 100))),
            ).fetchall()
        return list(reversed([dict(row) for row in rows]))

    def format_conversation(self, conversation_key, limit=30):
        rows = self.recent(conversation_key, limit)
        return "\n".join(
            "[%s] %s: %s" % (row["service"], row["speaker"], row["body"])
            for row in rows
        )

    @staticmethod
    def owner_context(query, max_chars=5000):
        """Retrieve existing JARVIS durable memory; no cross-chat leakage."""
        try:
            from memory.manager import MemoryManager
            context = MemoryManager().build_context(
                query=str(query or ""), max_personal=8, max_project=6,
                max_episodes=4, max_conversation=0,
            )
            return str(context or "")[:max_chars]
        except Exception:
            return "(Durable memory is temporarily unavailable.)"
