import pytest

from intelligence.unified_identity import IdentityGraph
from intelligence.action_policy import ActionPolicy


def test_identity_links_require_owner_confirmation(tmp_path):
    graph = IdentityGraph(tmp_path / "identity.db")
    with pytest.raises(PermissionError):
        graph.link("whatsapp", "jid-1", "Alex")
    identity = graph.link("whatsapp", "jid-1", "Alex", owner_confirmed=True)
    graph.link("instagram", "ig-42", "Alex", owner_confirmed=True, identity_id=identity)
    assert graph.resolve("whatsapp", "jid-1") == {"id": identity, "label": "Alex"}
    assert graph.resolve("instagram", "ig-42") == {"id": identity, "label": "Alex"}
    assert len(graph.linked_accounts(identity)) == 2


def test_action_policy_fails_closed_for_sensitive_actions():
    policy = ActionPolicy()
    assert not policy.evaluate(action="payment", opted_in=True, relevant=True)["allowed"]
    assert not policy.evaluate(action="reply")["allowed"]
    assert policy.evaluate(action="reply", opted_in=True, relevant=True)["allowed"]
    assert policy.evaluate(action="reply", explicit_request=True)["allowed"]
