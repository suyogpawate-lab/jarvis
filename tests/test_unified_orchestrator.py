import tempfile
from pathlib import Path

from intelligence.unified_context import UnifiedContext
from intelligence.orchestrator import UnifiedOrchestrator


def test_orchestrator_keeps_service_context_separate_when_keys_match(tmp_path):
    store = UnifiedContext(Path(tmp_path) / "events.db")
    orchestrator = UnifiedOrchestrator(context=store)
    orchestrator.ingest_event(
        service="whatsapp", conversation_key="same-key",
        external_id="wa-1", speaker="Alex", direction="incoming",
        body="WhatsApp-only detail",
    )
    orchestrator.ingest_event(
        service="instagram", conversation_key="same-key",
        external_id="ig-1", speaker="Alex", direction="incoming",
        body="Instagram-only detail",
    )
    wa = orchestrator.thread_context("whatsapp", "same-key")
    ig = orchestrator.thread_context("instagram", "same-key")
    assert "WhatsApp-only detail" in wa and "Instagram-only detail" not in wa
    assert "Instagram-only detail" in ig and "WhatsApp-only detail" not in ig
