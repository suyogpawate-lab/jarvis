import json
import os
import pytest

from integrations.oauth import OAuthPKCE, TokenStore


def test_oauth_state_is_single_use_and_token_is_private(tmp_path, monkeypatch):
    token_path = tmp_path / "tokens.json"
    store = TokenStore(token_path)
    client = OAuthPKCE(
        "example", "https://example.test/authorize",
        "https://example.test/token", "client-id",
        "http://127.0.0.1:8765/oauth/callback", ["read"],
        token_store=store,
    )
    flow = client.begin()
    assert "code_challenge_method=S256" in flow["authorization_url"]
    assert flow["state"]
    with pytest.raises(PermissionError):
        client.complete(code="abc", state="wrong")
    with pytest.raises(PermissionError):
        client.complete(code="abc", state=flow["state"])
    store.put("example", {"access_token": "secret", "refresh_token": "refresh"})
    assert store.get("example")["access_token"] == "secret"
    if os.name == "posix":
        assert (token_path.stat().st_mode & 0o777) == 0o600
    assert json.loads(token_path.read_text())["example"]["refresh_token"] == "refresh"


def test_oauth_requires_explicit_provider_configuration():
    with pytest.raises(ValueError):
        OAuthPKCE("example", "", "", "", "", [])
