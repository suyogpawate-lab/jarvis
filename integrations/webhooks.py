"""Webhook authentication and replay protection for supported API providers."""
import hashlib
import hmac
import threading
import time


class WebhookVerifier:
    """Fail-closed signature verifier; caller must configure provider secret."""
    def __init__(self, *, max_age_seconds=300, clock=time.time):
        self.max_age = max(30, int(max_age_seconds))
        self.clock = clock
        self._seen = set()
        self._lock = threading.Lock()

    def verify(self, provider, body, headers, secret, *, event_id=None):
        provider = str(provider).lower()
        if not secret:
            raise PermissionError("Webhook secret is not configured.")
        raw = body if isinstance(body, bytes) else str(body).encode("utf-8")
        headers = {str(k).lower(): str(v) for k, v in (headers or {}).items()}
        if provider in {"github", "meta"}:
            signature = headers.get("x-hub-signature-256", "")
            expected = "sha256=" + hmac.new(
                str(secret).encode("utf-8"), raw, hashlib.sha256
            ).hexdigest()
            if not hmac.compare_digest(signature, expected):
                raise PermissionError("Webhook signature is invalid.")
            identity = event_id or headers.get("x-github-delivery")
        else:
            timestamp = headers.get("x-webhook-timestamp", "")
            signature = headers.get("x-webhook-signature", "")
            try:
                stamp = int(timestamp)
            except (TypeError, ValueError):
                raise PermissionError("Webhook timestamp is missing or invalid.")
            if abs(self.clock() - stamp) > self.max_age:
                raise PermissionError("Webhook timestamp is outside the allowed window.")
            signed = timestamp.encode("ascii") + b"." + raw
            expected = hmac.new(
                str(secret).encode("utf-8"), signed, hashlib.sha256
            ).hexdigest()
            if not hmac.compare_digest(signature, expected):
                raise PermissionError("Webhook signature is invalid.")
            identity = event_id or headers.get("x-event-id")
        if identity:
            key = (provider, str(identity))
            with self._lock:
                if key in self._seen:
                    raise PermissionError("Webhook replay detected.")
                self._seen.add(key)
                if len(self._seen) > 10000:
                    self._seen = set(list(self._seen)[-5000:])
        return True
