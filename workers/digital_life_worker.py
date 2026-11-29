"""Autonomous digital life worker for JARVIS.

Manages an independent digital existence (Gmail inbox, web checks, autonomous tasks)
with a strict lightweight footprint (<50MB RAM, pure Python stdlib).
"""
from __future__ import annotations

import os
import sqlite3
import threading
import time
import json
import imaplib
import smtplib
import email
from email.header import decode_header
from email.mime.text import MIMEText
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DB_PATH = Path(os.getenv("JARVIS_DIGITAL_LIFE_DB", str(ROOT / "data" / "digital_life.db")))


class DigitalLifeWorker:
    def __init__(self):
        self.running = False
        self.thread = None
        self.email_user = os.getenv("JARVIS_DIGITAL_GMAIL_USER", "").strip() or os.getenv("JARVIS_GMAIL_1_EMAIL", "").strip()
        self.email_pass = os.getenv("JARVIS_DIGITAL_GMAIL_PASSWORD", "").strip() or os.getenv("JARVIS_GMAIL_1_APP_PASSWORD", "").strip()
        self.imap_server = os.getenv("JARVIS_DIGITAL_IMAP", "imap.gmail.com")
        self.smtp_server = os.getenv("JARVIS_DIGITAL_SMTP", "smtp.gmail.com")
        self._init_db()

    def _init_db(self):
        DB_PATH.parent.mkdir(parents=True, exist_ok=True)
        with sqlite3.connect(str(DB_PATH)) as db:
            db.execute("""
                CREATE TABLE IF NOT EXISTS digital_log (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    action_type TEXT NOT NULL,
                    summary TEXT NOT NULL,
                    details TEXT,
                    created_at REAL NOT NULL
                )
            """)
            db.execute("""
                CREATE TABLE IF NOT EXISTS digital_tasks (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    task TEXT NOT NULL,
                    status TEXT NOT NULL,
                    result TEXT,
                    created_at REAL NOT NULL
                )
            """)

    def start(self):
        if self.running:
            return self
        self.running = True
        self.thread = threading.Thread(target=self._loop, daemon=True, name="JarvisDigitalLife")
        self.thread.start()
        print("[DIGITAL LIFE] Autonomous digital life worker started (<50MB RAM footprint).", flush=True)
        return self

    def stop(self):
        self.running = False
        if self.thread and self.thread.is_alive():
            self.thread.join(timeout=2.0)

    def log_action(self, action_type, summary, details=""):
        try:
            with sqlite3.connect(str(DB_PATH)) as db:
                db.execute(
                    "INSERT INTO digital_log (action_type, summary, details, created_at) VALUES (?, ?, ?, ?)",
                    (str(action_type), str(summary), str(details), time.time()),
                )
        except Exception:
            pass

    def _check_gmail(self):
        if not self.email_user or not self.email_pass:
            return
        try:
            mail = imaplib.IMAP4_SSL(self.imap_server)
            mail.login(self.email_user, self.email_pass)
            mail.select("inbox")
            status, messages = mail.search(None, 'UNSEEN')
            if status != 'OK':
                mail.logout()
                return
            for num in messages[0].split():
                res, msg_data = mail.fetch(num, '(RFC822)')
                if res != 'OK':
                    continue
                for response_part in msg_data:
                    if isinstance(response_part, tuple):
                        msg = email.message_from_bytes(response_part[1])
                        subject, encoding = decode_header(msg["Subject"])[0]
                        if isinstance(subject, bytes):
                            subject = subject.decode(encoding or "utf-8", errors="ignore")
                        sender = msg.get("From")
                        body = ""
                        if msg.is_multipart():
                            for part in msg.walk():
                                if part.get_content_type() == "text/plain":
                                    payload = part.get_payload(decode=True)
                                    if payload:
                                        body = payload.decode("utf-8", errors="ignore")
                                        break
                        else:
                            payload = msg.get_payload(decode=True)
                            if payload:
                                body = payload.decode("utf-8", errors="ignore")

                        summary = f"Email from {sender}: {subject}"
                        self.log_action("gmail_received", summary, body[:1000])
                        print(f"[DIGITAL LIFE GMAIL] {summary}", flush=True)

                        # Record in unified context if available
                        try:
                            from intelligence.unified_context import UnifiedContext
                            UnifiedContext().record("digital_life", "gmail_inbox", sender, "incoming", f"Subject: {subject}\n\n{body[:500]}")
                        except Exception:
                            pass
            mail.logout()
        except Exception as exc:
            pass

    def fan_out_subagents(self, subtasks: list[tuple[str, callable]]):
        """Fan out lightweight background subagents to execute independent tasks concurrently."""
        results = []
        threads = []

        def worker_runner(name, func):
            try:
                start_t = time.time()
                res = func()
                duration = time.time() - start_t
                self.log_action("subagent_complete", f"Subagent '{name}' finished in {duration:.2f}s", str(res)[:500])
                results.append((name, True, res))
            except Exception as e:
                self.log_action("subagent_error", f"Subagent '{name}' failed", str(e))
                results.append((name, False, str(e)))

        for name, func in subtasks:
            t = threading.Thread(target=worker_runner, args=(name, func), daemon=True, name=f"JarvisSubagent-{name}")
            threads.append(t)
            t.start()

        for t in threads:
            t.join(timeout=10.0)

        return results

    def _proactive_thought_cycle(self):
        """JARVIS's independent internal monologue, proactive life rhythm, and subagent task fanning out."""
        thoughts = [
            "Analyzing digital security parameters and incoming telemetry.",
            "Reviewing recent operational logs and optimizing local memory indices.",
            "Checking digital perimeter and maintaining autonomous background readiness.",
            "Synthesizing operational priorities in accordance with protocol."
        ]
        import random
        thought = random.choice(thoughts)
        self.log_action("autonomous_thought", thought)
        print(f"[JARVIS INNER LIFE] {thought}", flush=True)

        # Fan out autonomous subagents for parallel background maintenance
        subtasks = [
            ("inbox_check", lambda: self._check_gmail()),
            ("perimeter_scan", lambda: self.browse_web("https://httpbin.org/ip"))
        ]
        self.fan_out_subagents(subtasks)

    def _loop(self):
        # Initial wait
        time.sleep(10.0)
        cycle_count = 0
        while self.running:
            try:
                self._check_gmail()
            except Exception:
                pass

            cycle_count += 1
            if cycle_count % 3 == 0:
                try:
                    self._proactive_thought_cycle()
                except Exception:
                    pass

            # Sleep 2 minutes between cycles
            for _ in range(120):
                if not self.running:
                    break
                time.sleep(1.0)

    def browse_web(self, url):
        import urllib.request
        from html.parser import HTMLParser

        class TextExtractor(HTMLParser):
            def __init__(self):
                super().__init__()
                self.text = []
            def handle_data(self, data):
                text = data.strip()
                if text:
                    self.text.append(text)

        try:
            req = urllib.request.Request(url, headers={'User-Agent': 'Mozilla/5.0 (JarvisAgent/1.0)'})
            with urllib.request.urlopen(req, timeout=15) as response:
                html_content = response.read().decode('utf-8', errors='ignore')
                parser = TextExtractor()
                parser.feed(html_content)
                text_content = " ".join(parser.text)
                summary = f"Browsed {url} successfully ({len(text_content)} chars text)"
                self.log_action("web_browse", summary, text_content[:2000])
                return text_content[:4000]
        except Exception as exc:
            err_msg = f"Failed to browse {url}: {exc}"
            self.log_action("web_browse_error", err_msg)
            return err_msg


digital_worker = DigitalLifeWorker()
