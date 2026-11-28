import hashlib
import hmac
import json
import time

import pytest

from integrations.providers import ProviderAPI, ProviderRegistry
from integrations.webhooks import WebhookVerifier


class Store:
    def __init__(self, token=None):
        self.token = token or {}

    def get(self, provider):
        return dict(self.token)


class Response:
    status_code = 200
    content = b'{"ok":true}'

    def json(self):
        return {"ok": True}


class Session:
    def __init__(self):
        self.calls = []

    def request(self, *args, **kwargs):
        self.calls.append((args, kwargs))
        return Response()


def test_registry_lists_unconfigured_providers_without_connecting(monkeypatch):
    for name in ("JARVIS_GOOGLE_CLIENT_ID", "JARVIS_GITHUB_CLIENT_ID",
                 "JARVIS_REDDIT_CLIENT_ID", "JARVIS_YOUTUBE_CLIENT_ID",
                 "JARVIS_META_CLIENT_ID", "JARVIS_LINKEDIN_CLIENT_ID"):
        monkeypatch.delenv(name, raising=False)
    rows = ProviderRegistry(token_store=Store()).list()
    assert {row["provider"] for row in rows} == {
        "google", "github", "reddit", "youtube", "meta", "linkedin"
    }
    assert not any(row["connected"] for row in rows)


def test_provider_api_requires_oauth_token():
    with pytest.raises(PermissionError):
        ProviderAPI("github", token_store=Store()).request("GET", "user")


def test_provider_api_host_pinning_and_no_redirects():
    session = Session()
    api = ProviderAPI("github", token_store=Store({"access_token": "test"}),
                      session=session)
    assert api.request("GET", "user") == {"ok": True}
    args, kwargs = session.calls[0]
    assert args[0] == "GET"
    assert args[1] == "https://api.github.com/user"
    assert kwargs["allow_redirects"] is False
    with pytest.raises(ValueError):
        api.request("GET", "https://example.com/steal")


def test_github_webhook_signature_and_replay_protection():
    secret = "secret"
    body = b'{"action":"opened"}'
    signature = "sha256=" + hmac.new(secret.encode(), body, hashlib.sha256).hexdigest()
    verifier = WebhookVerifier()
    assert verifier.verify("github", body, {"X-Hub-Signature-256": signature},
                           secret, event_id="delivery-1")
    with pytest.raises(PermissionError, match="replay"):
        verifier.verify("github", body, {"X-Hub-Signature-256": signature},
                        secret, event_id="delivery-1")
    with pytest.raises(PermissionError):
        verifier.verify("github", body, {"X-Hub-Signature-256": "sha256=bad"},
                        secret)


def test_timestamped_webhook_rejects_stale_payload():
    now = 1_800_000_000
    body = b"event"
    secret = "secret"
    stamp = str(now - 1000)
    sig = hmac.new(secret.encode(), stamp.encode() + b"." + body,
                   hashlib.sha256).hexdigest()
    verifier = WebhookVerifier(clock=lambda: now)
    with pytest.raises(PermissionError, match="outside"):
        verifier.verify("generic", body, {
            "X-Webhook-Timestamp": stamp, "X-Webhook-Signature": sig
        }, secret)
