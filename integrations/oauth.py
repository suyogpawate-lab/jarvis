"""Provider-neutral OAuth 2.0 Authorization Code + PKCE support for JARVIS.

Tokens are stored only in JARVIS's private app directory with restrictive
permissions. Provider scopes must be explicit; this module never requests
provider-wide permissions implicitly.
"""
import base64
import hashlib
import json
import os
import secrets
import threading
import time
from pathlib import Path
from urllib.parse import urlencode

import requests


_ROOT = Path(__file__).resolve().parents[1]
_DEFAULT_TOKEN_FILE = Path(os.getenv(
    "JARVIS_OAUTH_TOKEN_FILE", str(_ROOT / "data" / "integrations" / "tokens.json")
)).expanduser()
_PENDING_TTL = 600
_LOCK = threading.RLock()


def _b64url(raw):
    return base64.urlsafe_b64encode(raw).rstrip(b"=").decode("ascii")


class TokenStore:
    """Atomic local token store; never logs or returns tokens in status output."""

    def __init__(self, path=None):
        self.path = Path(path) if path else _DEFAULT_TOKEN_FILE
        self.path.parent.mkdir(parents=True, exist_ok=True)

    def _read(self):
        try:
            value = json.loads(self.path.read_text(encoding="utf-8"))
            return value if isinstance(value, dict) else {}
        except (OSError, ValueError):
            return {}

    def get(self, provider):
        with _LOCK:
            value = self._read().get(str(provider), {})
            return dict(value) if isinstance(value, dict) else {}

    def put(self, provider, token):
        if not isinstance(token, dict) or not token.get("access_token"):
            raise ValueError("A valid access_token is required.")
        with _LOCK:
            data = self._read()
            data[str(provider)] = dict(token)
            temp = self.path.with_suffix(self.path.suffix + ".tmp")
            temp.write_text(json.dumps(data, separators=(",", ":")), encoding="utf-8")
            try:
                temp.chmod(0o600)
            except OSError:
                pass
            temp.replace(self.path)
            try:
                self.path.chmod(0o600)
            except OSError:
                pass

    def delete(self, provider):
        with _LOCK:
            data = self._read()
            existed = str(provider) in data
            data.pop(str(provider), None)
            temp = self.path.with_suffix(self.path.suffix + ".tmp")
            temp.write_text(json.dumps(data, separators=(",", ":")), encoding="utf-8")
            try:
                temp.chmod(0o600)
            except OSError:
                pass
            temp.replace(self.path)
            try:
                self.path.chmod(0o600)
            except OSError:
                pass
            return existed


class OAuthPKCE:
    """Short-lived PKCE state machine; one authorization flow per provider."""

    def __init__(self, provider, authorize_url, token_url, client_id,
                 redirect_uri, scopes, *, client_secret="", token_store=None,
                 timeout=20, authorize_params=None, token_auth="body"):
        self.provider = str(provider).strip().lower()
        self.authorize_url = str(authorize_url).strip()
        self.token_url = str(token_url).strip()
        self.client_id = str(client_id).strip()
        self.redirect_uri = str(redirect_uri).strip()
        self.scopes = tuple(str(s).strip() for s in scopes if str(s).strip())
        self.client_secret = str(client_secret or "")
        self.authorize_params = dict(authorize_params or {})
        self.token_auth = str(token_auth or "body")
        if self.token_auth not in {"body", "basic"}:
            raise ValueError("token_auth must be body or basic.")
        self.token_store = token_store or TokenStore()
        self.timeout = max(5, min(int(timeout), 60))
        self._pending = {}
        self._lock = threading.RLock()
        if not all((self.provider, self.authorize_url, self.token_url,
                    self.client_id, self.redirect_uri)):
            raise ValueError("OAuth provider endpoints, client_id and redirect_uri are required.")

    def begin(self):
        verifier = _b64url(secrets.token_bytes(48))
        challenge = _b64url(hashlib.sha256(verifier.encode("ascii")).digest())
        state = secrets.token_urlsafe(32)
        now = time.time()
        with self._lock:
            self._pending = {
                key: value for key, value in self._pending.items()
                if now - value["created_at"] <= _PENDING_TTL
            }
            self._pending[state] = {"verifier": verifier, "created_at": now}
        params = {
            **self.authorize_params,
            "response_type": "code",
            "client_id": self.client_id,
            "redirect_uri": self.redirect_uri,
            "scope": " ".join(self.scopes),
            "state": state,
            "code_challenge": challenge,
            "code_challenge_method": "S256",
        }
        return {"authorization_url": self.authorize_url + "?" + urlencode(params),
                "state": state, "expires_in": _PENDING_TTL}

    def complete(self, *, code, state):
        code, state = str(code or "").strip(), str(state or "").strip()
        if not code or not state:
            raise ValueError("OAuth callback requires code and state.")
        with self._lock:
            pending = self._pending.pop(state, None)
        if not pending or time.time() - pending["created_at"] > _PENDING_TTL:
            raise PermissionError("OAuth state is invalid, expired, or already used.")
        payload = {
            "grant_type": "authorization_code",
            "code": code,
            "redirect_uri": self.redirect_uri,
            "client_id": self.client_id,
            "code_verifier": pending["verifier"],
        }
        headers = {"Accept": "application/json"}
        auth = None
        if self.client_secret and self.token_auth == "basic":
            auth = (self.client_id, self.client_secret)
        else:
            payload["client_id"] = self.client_id
            if self.client_secret:
                payload["client_secret"] = self.client_secret
        response = requests.post(self.token_url, data=payload, auth=auth,
                                 headers=headers, timeout=self.timeout,
                                 allow_redirects=False)
        if response.status_code not in (200, 201):
            raise RuntimeError("OAuth token exchange failed (HTTP %s)." % response.status_code)
        token = response.json()
        if not token.get("access_token"):
            raise RuntimeError("OAuth provider returned no access token.")
        token["obtained_at"] = int(time.time())
        self.token_store.put(self.provider, token)
        return {"connected": True, "provider": self.provider,
                "expires_in": token.get("expires_in")}

    def refresh(self):
        token = self.token_store.get(self.provider)
        refresh_token = token.get("refresh_token")
        if not refresh_token:
            return {"connected": bool(token.get("access_token")),
                    "refreshed": False, "reason": "No refresh token; reconnect may be required."}
        payload = {"grant_type": "refresh_token", "refresh_token": refresh_token,
                   "client_id": self.client_id}
        headers = {"Accept": "application/json"}
        auth = None
        if self.client_secret and self.token_auth == "basic":
            auth = (self.client_id, self.client_secret)
        else:
            payload["client_id"] = self.client_id
            if self.client_secret:
                payload["client_secret"] = self.client_secret
        response = requests.post(self.token_url, data=payload, auth=auth,
                                 headers=headers, timeout=self.timeout,
                                 allow_redirects=False)
        if response.status_code not in (200, 201):
            raise RuntimeError("OAuth token refresh failed (HTTP %s)." % response.status_code)
        updated = response.json()
        if not updated.get("access_token"):
            raise RuntimeError("OAuth provider returned no refreshed access token.")
        updated.setdefault("refresh_token", refresh_token)
        updated["obtained_at"] = int(time.time())
        self.token_store.put(self.provider, updated)
        return {"connected": True, "refreshed": True, "provider": self.provider}
