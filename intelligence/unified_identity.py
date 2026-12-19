"""Explicit cross-service identity links for JARVIS.

Links are never inferred from names, phone numbers, avatars, or message text.
Only owner-confirmed links can join service identities.
"""
import os
import sqlite3
import threading
from pathlib import Path

_ROOT = Path(__file__).resolve().parents[1]
_DEFAULT_DB = Path(os.getenv("JARVIS_UNIFIED_CONTEXT_DB", str(_ROOT / "data" / "unified_context.db")))
_LOCK = threading.RLock()


class IdentityGraph:
    def __init__(self, db_path=None):
        self.db_path = Path(db_path) if db_path else _DEFAULT_DB
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        with _LOCK, self._connect() as db:
            db.execute("""CREATE TABLE IF NOT EXISTS identities (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                label TEXT NOT NULL,
                created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
            )""")
            db.execute("""CREATE TABLE IF NOT EXISTS identity_links (
                service TEXT NOT NULL,
                external_id TEXT NOT NULL,
                identity_id INTEGER NOT NULL REFERENCES identities(id),
                verified INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(service, external_id)
            )""")
            db.execute("CREATE INDEX IF NOT EXISTS idx_identity_links_identity ON identity_links(identity_id)")

    def _connect(self):
        db = sqlite3.connect(str(self.db_path), timeout=10)
        db.execute("PRAGMA foreign_keys=ON")
        return db

    def link(self, service, external_id, label, *, owner_confirmed=False, identity_id=None):
        service = str(service or "").strip().lower()
        external_id = str(external_id or "").strip()
        label = str(label or "").strip()
        if not owner_confirmed:
            raise PermissionError("Cross-service identity links require explicit owner confirmation.")
        if not service or not external_id or not label:
            raise ValueError("service, external_id and label are required.")
        with _LOCK, self._connect() as db:
            row = db.execute(
                "SELECT identity_id FROM identity_links WHERE service=? AND external_id=?",
                (service, external_id),
            ).fetchone()
            if row:
                db.execute("UPDATE identity_links SET verified=1 WHERE service=? AND external_id=?",
                           (service, external_id))
                return int(row[0])
            if identity_id is not None:
                db.execute("INSERT OR REPLACE INTO identity_links(service, external_id, identity_id, verified) VALUES (?, ?, ?, 1)",
                           (service, external_id, int(identity_id)))
                return int(identity_id)
            cur = db.execute("INSERT INTO identities(label) VALUES (?)", (label[:120],))
            identity_id = int(cur.lastrowid)
            db.execute("INSERT INTO identity_links(service, external_id, identity_id, verified) VALUES (?, ?, ?, 1)",
                       (service, external_id, identity_id))
            return identity_id

    def resolve(self, service, external_id):
        with _LOCK, self._connect() as db:
            row = db.execute(
                """SELECT i.id, i.label FROM identities i
                   JOIN identity_links l ON l.identity_id=i.id
                   WHERE l.service=? AND l.external_id=? AND l.verified=1""",
                (str(service or "").strip().lower(), str(external_id or "").strip()),
            ).fetchone()
        return {"id": int(row[0]), "label": row[1]} if row else None

    def linked_accounts(self, identity_id):
        with _LOCK, self._connect() as db:
            rows = db.execute(
                """SELECT service, external_id FROM identity_links
                   WHERE identity_id=? AND verified=1 ORDER BY service""",
                (int(identity_id),),
            ).fetchall()
        return [{"service": row[0], "external_id": row[1]} for row in rows]
