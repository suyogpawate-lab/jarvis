"""Shared event and action coordination for connected JARVIS services.

This module is intentionally a lightweight coordinator, not a new background
poller. Service adapters own provider-specific sync and call ingest_event().
"""
from intelligence.unified_context import UnifiedContext
from intelligence.unified_identity import IdentityGraph
from intelligence.action_policy import ActionPolicy


class UnifiedOrchestrator:
    def __init__(self, context=None, identities=None, policy=None):
        self.context = context or UnifiedContext()
        self.identities = identities or IdentityGraph()
        self.policy = policy or ActionPolicy()

    def ingest_event(self, *, service, conversation_key, external_id,
                     speaker, direction, body):
        """Persist one event in its service/thread partition; deduplicate by ID."""
        return self.context.record(
            service, conversation_key, speaker, direction, body,
            external_id=external_id,
        )

    def thread_context(self, service, conversation_key, limit=20):
        """Return only this exact service/thread's history."""
        rows = self.context.recent(conversation_key, limit=limit)
        rows = [row for row in rows if row.get("service") == str(service).lower()]
        return "\n".join(
            "[{direction}] {speaker}: {body}".format(**row)
            for row in rows
        )

    def authorize_action(self, **request):
        return self.policy.evaluate(**request)
