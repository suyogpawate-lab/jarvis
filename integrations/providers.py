"""Official-API provider registry and constrained REST clients.

This is a capability boundary, not a promise that accounts are connected.
Each provider requires its own developer app credentials, consented scopes,
and API eligibility. No screen scraping or Android UI automation is used.
"""
from dataclasses import dataclass
import os
from urllib.parse import urljoin, urlparse

import requests

from .oauth import OAuthPKCE, TokenStore


@dataclass(frozen=True)
class Provider:
    key: str
    authorize_url: str
    token_url: str
    api_base: str
    client_id_env: str
    client_secret_env: str
    scopes_env: str
    default_scopes: tuple
    allowed_hosts: tuple


PROVIDERS = {
    "google": Provider(
        "google", "https://accounts.google.com/o/oauth2/v2/auth",
        "https://oauth2.googleapis.com/token", "https://gmail.googleapis.com/gmail/v1/",
        "JARVIS_GOOGLE_CLIENT_ID", "JARVIS_GOOGLE_CLIENT_SECRET",
        "JARVIS_GOOGLE_SCOPES",
        ("https://www.googleapis.com/auth/gmail.readonly",
         "https://www.googleapis.com/auth/gmail.send",
         "https://www.googleapis.com/auth/calendar.events.readonly"),
        ("gmail.googleapis.com", "www.googleapis.com")),
    "github": Provider(
        "github", "https://github.com/login/oauth/authorize",
        "https://github.com/login/oauth/access_token", "https://api.github.com/",
        "JARVIS_GITHUB_CLIENT_ID", "JARVIS_GITHUB_CLIENT_SECRET",
        "JARVIS_GITHUB_SCOPES", ("repo", "read:user", "notifications"),
        ("api.github.com",)),
    "reddit": Provider(
        "reddit", "https://www.reddit.com/api/v1/authorize",
        "https://www.reddit.com/api/v1/access_token", "https://oauth.reddit.com/",
        "JARVIS_REDDIT_CLIENT_ID", "JARVIS_REDDIT_CLIENT_SECRET",
        "JARVIS_REDDIT_SCOPES", ("identity", "read", "privatemessages"),
        ("oauth.reddit.com",)),
    "youtube": Provider(
        "youtube", "https://accounts.google.com/o/oauth2/v2/auth",
        "https://oauth2.googleapis.com/token", "https://youtube.googleapis.com/youtube/v3/",
        "JARVIS_YOUTUBE_CLIENT_ID", "JARVIS_YOUTUBE_CLIENT_SECRET",
        "JARVIS_YOUTUBE_SCOPES",
        ("https://www.googleapis.com/auth/youtube.readonly",),
        ("youtube.googleapis.com", "www.googleapis.com")),
    "meta": Provider(
        "meta", "https://www.facebook.com/v26.0/dialog/oauth",
        "https://graph.facebook.com/v26.0/oauth/access_token",
        "https://graph.facebook.com/v26.0/",
        "JARVIS_META_CLIENT_ID", "JARVIS_META_CLIENT_SECRET",
        "JARVIS_META_SCOPES", ("pages_show_list", "pages_read_engagement"),
        ("graph.facebook.com",)),
    "linkedin": Provider(
        "linkedin", "https://www.linkedin.com/oauth/v2/authorization",
        "https://www.linkedin.com/oauth/v2/accessToken", "https://api.linkedin.com/v2/",
        "JARVIS_LINKEDIN_CLIENT_ID", "JARVIS_LINKEDIN_CLIENT_SECRET",
        "JARVIS_LINKEDIN_SCOPES", ("openid", "profile", "email"),
        ("api.linkedin.com",)),
}


class ProviderRegistry:
    def __init__(self, *, token_store=None, redirect_uri=None):
        self.token_store = token_store or TokenStore()
        self.redirect_uri = redirect_uri or os.getenv(
            "JARVIS_OAUTH_REDIRECT_URI", "http://127.0.0.1:8767/callback"
        )

    def list(self):
        return [{
            "provider": p.key,
            "configured": bool(os.getenv(p.client_id_env)),
            "connected": bool(self.token_store.get(p.key).get("access_token")),
            "requires_provider_app": True,
        } for p in PROVIDERS.values()]

    def oauth(self, name):
        key = str(name).lower()
        if key not in PROVIDERS:
            raise KeyError("Unsupported provider: " + key)
        p = PROVIDERS[key]
        client_id = os.getenv(p.client_id_env, "").strip()
        if not client_id:
            raise RuntimeError("Set " + p.client_id_env + " before connecting " + key + ".")
        raw_scopes = os.getenv(p.scopes_env, "").strip()
        scopes = tuple(raw_scopes.split()) if raw_scopes else p.default_scopes
        authorize_params = {}
        token_auth = "body"
        if key in {"google", "youtube"}:
            authorize_params = {"access_type": "offline", "prompt": "consent"}
        elif key == "reddit":
            authorize_params = {"duration": "permanent"}
            token_auth = "basic"
        return OAuthPKCE(
            key, p.authorize_url, p.token_url, client_id, self.redirect_uri,
            scopes, client_secret=os.getenv(p.client_secret_env, ""),
            token_store=self.token_store, authorize_params=authorize_params,
            token_auth=token_auth,
        )


class ProviderAPI:
    """Small host-pinned API client; callers still enforce action policy."""
    def __init__(self, provider, *, token_store=None, timeout=20, session=None):
        key = str(provider).lower()
        if key not in PROVIDERS:
            raise KeyError("Unsupported provider: " + key)
        self.provider = PROVIDERS[key]
        self.token_store = token_store or TokenStore()
        self.timeout = max(5, min(int(timeout), 45))
        self.session = session or requests.Session()

    def request(self, method, path, *, params=None, json_body=None, data=None):
        method = str(method).upper()
        if method not in {"GET", "POST", "PUT", "PATCH", "DELETE"}:
            raise ValueError("Unsupported HTTP method.")
        url = urljoin(self.provider.api_base, str(path).lstrip("/"))
        parsed = urlparse(url)
        if parsed.scheme != "https" or parsed.hostname not in self.provider.allowed_hosts:
            raise ValueError("Provider API URL is outside the approved host boundary.")
        token = self.token_store.get(self.provider.key).get("access_token")
        if not token:
            raise PermissionError("Provider is not connected; complete OAuth first.")
        headers = {"Authorization": "Bearer " + token, "Accept": "application/json"}
        if self.provider.key == "github":
            headers["X-GitHub-Api-Version"] = "2022-11-28"
        response = self.session.request(
            method, url, params=params, json=json_body, data=data,
            headers=headers, timeout=self.timeout, allow_redirects=False,
        )
        if response.status_code in (301, 302, 303, 307, 308):
            raise RuntimeError("Provider API redirects are not followed.")
        if response.status_code == 401:
            try:
                refresh = ProviderRegistry(token_store=self.token_store).oauth(
                    self.provider.key
                ).refresh()
            except Exception as exc:
                raise PermissionError(
                    "Provider authorization expired; reconnect may be required."
                ) from exc
            if not refresh.get("refreshed"):
                raise PermissionError(
                    "Provider authorization expired; reconnect may be required."
                )
            headers["Authorization"] = "Bearer " + self.token_store.get(
                self.provider.key
            )["access_token"]
            response = self.session.request(
                method, url, params=params, json=json_body, data=data,
                headers=headers, timeout=self.timeout, allow_redirects=False,
            )
            if response.status_code == 401:
                raise PermissionError("Provider rejected refreshed authorization.")
        if response.status_code >= 400:
            raise RuntimeError("Provider API returned HTTP %s." % response.status_code)
        if response.status_code == 204 or not response.content:
            return None
        return response.json()
