"""Detached periodic sync worker for native provider APIs.

Only connected providers are queued. Sync is read-only and writes normalized
provider events into the service-partitioned local context database.
"""
import json
import os
import signal
import threading
import time

from intelligence.unified_context import UnifiedContext
from .background import BackgroundTaskQueue
from .connectors import (
    GmailConnector, GitHubConnector, RedditConnector,
    YouTubeConnector, MetaPagesConnector, LinkedInProfileConnector,
)
from .providers import ProviderRegistry
from .webhook_server import create_server


STOP = threading.Event()
INTERVAL = max(300, int(os.getenv("JARVIS_INTEGRATION_SYNC_INTERVAL", "900")))


def _summary(provider, payload):
    context = UnifiedContext()
    rows = payload if isinstance(payload, list) else [payload]
    count = 0
    for index, item in enumerate(rows):
        if not isinstance(item, dict):
            continue
        external_id = str(item.get("id") or item.get("external_id") or
                          item.get("delivery_id") or item.get("url") or
                          (provider + ":" + str(index)))
        body = json.dumps(item, ensure_ascii=False, separators=(",", ":"))[:6000]
        if context.record(provider, "owner:" + provider, provider, "sync",
                          body, external_id=external_id):
            count += 1
    return count


def _sync(provider):
    if provider == "google":
        connector = GmailConnector()
        data = connector.list_messages(query="newer_than:30d", limit=15)
        rows = []
        for message in data.get("messages", []):
            message_id = message.get("id")
            if not message_id:
                continue
            item = connector.get_message(message_id, format="metadata")
            headers = {h.get("name", "").lower(): h.get("value", "")
                       for h in (item.get("payload", {}).get("headers") or [])}
            rows.append({"id": message_id, "threadId": item.get("threadId"),
                         "from": headers.get("from"), "subject": headers.get("subject"),
                         "date": headers.get("date"), "snippet": item.get("snippet")})
        return _summary(provider, rows)
    if provider == "github":
        return _summary(provider, GitHubConnector().notifications(limit=30))
    if provider == "reddit":
        data = RedditConnector().front_page(sort="hot", limit=25)
        children = (data.get("data") or {}).get("children", [])
        rows = [x.get("data", {}) for x in children if isinstance(x, dict)]
        rows = [x for x in rows if not x.get("over_18")]
        return _summary(provider, rows)
    if provider == "youtube":
        data = YouTubeConnector().subscriptions(limit=25)
        return _summary(provider, data.get("items", []))
    if provider == "meta":
        data = MetaPagesConnector().pages()
        return _summary(provider, data.get("data", []))
    if provider == "linkedin":
        return _summary(provider, LinkedInProfileConnector().profile())
    raise LookupError("No native sync handler for " + str(provider))


def _store_webhook(provider, payload):
    event = payload.get("payload") if isinstance(payload, dict) else {}
    if not isinstance(event, dict):
        event = {"event": event}
    event["delivery_id"] = payload.get("delivery_id")
    return _summary(provider, [event])


def main():
    queue = BackgroundTaskQueue()
    for provider in ("google", "github", "reddit", "youtube", "meta", "linkedin"):
        queue.register(provider, "sync", lambda _payload, p=provider: _sync(p))
    queue.register("github", "webhook", lambda payload: _store_webhook("github", payload))
    queue.register("meta", "webhook", lambda payload: _store_webhook("meta", payload))
    registry = ProviderRegistry()
    server = create_server(queue)
    server_thread = threading.Thread(
        target=server.serve_forever, name="jarvis-provider-webhooks", daemon=True
    )
    server_thread.start()
    queue.start()
    try:
        while not STOP.is_set():
            for row in registry.list():
                if row["connected"]:
                    queue.enqueue(row["provider"], "sync", {})
            STOP.wait(INTERVAL)
    finally:
        server.shutdown()
        server.server_close()
        queue.stop()


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, lambda *_: STOP.set())
    signal.signal(signal.SIGINT, lambda *_: STOP.set())
    main()
