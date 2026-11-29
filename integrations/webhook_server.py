"""Loopback webhook receiver for GitHub and Meta provider events.

Expose this port through a trusted HTTPS reverse proxy/tunnel only when needed.
The receiver itself binds to loopback and never accepts unsigned payloads.
"""
import hashlib
import json
import os
from http.server import BaseHTTPRequestHandler, HTTPServer

from .background import BackgroundTaskQueue
from .webhooks import WebhookVerifier


def create_server(queue, *, host="127.0.0.1", port=None):
    verifier = WebhookVerifier()
    port = int(port or os.getenv("JARVIS_WEBHOOK_PORT", "8768"))

    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            routes = {
                "/github": ("github", os.getenv("JARVIS_GITHUB_WEBHOOK_SECRET", "")),
                "/meta": ("meta", os.getenv("JARVIS_META_WEBHOOK_SECRET", "")),
            }
            route = routes.get(self.path)
            if not route:
                self.send_error(404)
                return
            provider, secret = route
            length = int(self.headers.get("Content-Length", "0") or 0)
            if length < 1 or length > 1024 * 1024:
                self.send_error(413)
                return
            body = self.rfile.read(length)
            delivery = self.headers.get("X-GitHub-Delivery") or hashlib.sha256(body).hexdigest()
            try:
                verifier.verify(provider, body, self.headers, secret, event_id=delivery)
                payload = json.loads(body.decode("utf-8"))
                queue.enqueue(provider, "webhook", {
                    "delivery_id": delivery, "payload": payload
                })
            except (ValueError, UnicodeDecodeError):
                self.send_error(400, "Invalid JSON payload")
                return
            except PermissionError:
                self.send_error(401, "Webhook verification failed")
                return
            except Exception:
                self.send_error(503, "Webhook queue unavailable")
                return
            self.send_response(202)
            self.send_header("Content-Length", "0")
            self.end_headers()

        def do_GET(self):
            if self.path.startswith("/meta"):
                from urllib.parse import parse_qs, urlparse
                query = parse_qs(urlparse(self.path).query)
                mode = (query.get("hub.mode") or [""])[0]
                token = (query.get("hub.verify_token") or [""])[0]
                challenge = (query.get("hub.challenge") or [""])[0]
                expected = os.getenv("JARVIS_META_WEBHOOK_VERIFY_TOKEN", "")
                if mode == "subscribe" and expected and token == expected:
                    raw = challenge.encode("utf-8")
                    self.send_response(200)
                    self.send_header("Content-Type", "text/plain")
                    self.send_header("Content-Length", str(len(raw)))
                    self.end_headers()
                    self.wfile.write(raw)
                    return
            self.send_error(404)

        def log_message(self, *_args):
            return

    return HTTPServer((host, port), Handler)
