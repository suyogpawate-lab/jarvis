"""Small durable queue for provider API/webhook work.

This module deliberately contains no Android UI automation. Provider adapters
must use official APIs and call enqueue() for webhook or sync work. A supervisor
must keep the worker process alive; Android may still stop background processes.
"""
import json
import os
import sqlite3
import threading
import time
import uuid
from pathlib import Path


_ROOT = Path(__file__).resolve().parents[1]
_DEFAULT_DB = Path(os.getenv(
    "JARVIS_INTEGRATION_QUEUE_DB",
    str(_ROOT / "data" / "integrations" / "queue.db"),
)).expanduser()


class BackgroundTaskQueue:
    """SQLite-backed, at-least-once task queue for API connector operations."""

    def __init__(self, path=None, *, max_attempts=5, poll_interval=1.0):
        self.path = Path(path) if path else _DEFAULT_DB
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.max_attempts = max(1, int(max_attempts))
        self.poll_interval = max(0.1, float(poll_interval))
        self._handlers = {}
        self._stop = threading.Event()
        self._thread = None
        self._initialize()

    def _connect(self):
        db = sqlite3.connect(str(self.path), timeout=10)
        db.row_factory = sqlite3.Row
        return db

    def _initialize(self):
        with self._connect() as db:
            db.execute("""
                CREATE TABLE IF NOT EXISTS integration_jobs (
                    id TEXT PRIMARY KEY,
                    provider TEXT NOT NULL,
                    operation TEXT NOT NULL,
                    payload TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'queued',
                    attempts INTEGER NOT NULL DEFAULT 0,
                    run_after REAL NOT NULL,
                    created_at REAL NOT NULL,
                    updated_at REAL NOT NULL,
                    last_error TEXT
                )
            """)
            db.execute("""
                CREATE INDEX IF NOT EXISTS idx_integration_jobs_ready
                ON integration_jobs(status, run_after, created_at)
            """)

    def register(self, provider, operation, handler):
        if not callable(handler):
            raise TypeError("handler must be callable")
        self._handlers[(str(provider).lower(), str(operation))] = handler

    def enqueue(self, provider, operation, payload=None, *, run_after=None):
        provider = str(provider).strip().lower()
        operation = str(operation).strip()
        if not provider or not operation:
            raise ValueError("provider and operation are required")
        now = time.time()
        job_id = uuid.uuid4().hex
        encoded = json.dumps(payload or {}, separators=(",", ":"))
        with self._connect() as db:
            db.execute(
                """INSERT INTO integration_jobs
                   (id, provider, operation, payload, status, run_after,
                    created_at, updated_at)
                   VALUES (?, ?, ?, ?, 'queued', ?, ?, ?)""",
                (job_id, provider, operation, encoded,
                 float(run_after if run_after is not None else now), now, now),
            )
        return job_id

    def _claim(self):
        now = time.time()
        with self._connect() as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute(
                """SELECT * FROM integration_jobs
                   WHERE (status IN ('queued', 'retry') AND run_after <= ?)
                      OR (status='running' AND updated_at <= ?)
                   ORDER BY run_after, created_at LIMIT 1""",
                (now, now - 300),
            ).fetchone()
            if row is None:
                db.commit()
                return None
            changed = db.execute(
                """UPDATE integration_jobs
                   SET status='running', attempts=attempts+1, updated_at=?
                   WHERE id=? AND status IN ('queued', 'retry', 'running')""",
                (now, row["id"]),
            ).rowcount
            db.commit()
            if not changed:
                return None
            result = dict(row)
            result["attempts"] += 1
            result["status"] = "running"
            return result

    def run_once(self):
        """Execute at most one ready job; exposed for deterministic tests."""
        job = self._claim()
        if job is None:
            return False
        handler = self._handlers.get((job["provider"], job["operation"]))
        try:
            if handler is None:
                raise LookupError("No handler registered for this provider operation.")
            handler(json.loads(job["payload"]))
        except Exception as exc:
            now = time.time()
            terminal = job["attempts"] >= self.max_attempts
            delay = min(300, 2 ** min(job["attempts"], 8))
            with self._connect() as db:
                db.execute(
                    """UPDATE integration_jobs SET status=?, run_after=?,
                       updated_at=?, last_error=? WHERE id=?""",
                    ("failed" if terminal else "retry",
                     now + delay, now, str(exc)[:500], job["id"]),
                )
        else:
            with self._connect() as db:
                db.execute(
                    """UPDATE integration_jobs SET status='done',
                       updated_at=?, last_error=NULL WHERE id=?""",
                    (time.time(), job["id"]),
                )
        return True

    def status(self, job_id):
        with self._connect() as db:
            row = db.execute(
                "SELECT id, provider, operation, status, attempts, run_after, last_error "
                "FROM integration_jobs WHERE id=?", (str(job_id),)
            ).fetchone()
        return dict(row) if row else None

    def start(self):
        if self._thread and self._thread.is_alive():
            return False
        self._stop.clear()

        def worker():
            while not self._stop.is_set():
                if not self.run_once():
                    self._stop.wait(self.poll_interval)

        self._thread = threading.Thread(
            target=worker, name="jarvis-integration-worker", daemon=True
        )
        self._thread.start()
        return True

    def stop(self, timeout=5):
        self._stop.set()
        if self._thread and self._thread.is_alive():
            self._thread.join(max(0.1, float(timeout)))
        return not (self._thread and self._thread.is_alive())
