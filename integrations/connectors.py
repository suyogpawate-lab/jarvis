"""Typed, minimal official-API operations for common provider workflows.

These methods perform only the named API call. The caller must apply the
central action policy before writes and must never infer consent from a token.
"""
import base64
from email.message import EmailMessage
from urllib.parse import quote

from .providers import ProviderAPI


class GmailConnector:
    def __init__(self, **kwargs):
        self.api = ProviderAPI("google", **kwargs)

    def list_messages(self, *, query="", limit=20, page_token=None):
        params = {"maxResults": max(1, min(int(limit), 100))}
        if query:
            params["q"] = str(query)
        if page_token:
            params["pageToken"] = str(page_token)
        return self.api.request("GET", "users/me/messages", params=params) or {}

    def get_message(self, message_id, *, format="full"):
        if format not in {"minimal", "metadata", "full"}:
            raise ValueError("Unsupported Gmail message format.")
        return self.api.request(
            "GET", "users/me/messages/" + quote(str(message_id), safe=""),
            params={"format": format},
        )

    def send_message(self, *, to, subject, body, reply_to=None):
        msg = EmailMessage()
        msg["To"] = str(to)
        msg["Subject"] = str(subject)
        if reply_to:
            msg["In-Reply-To"] = str(reply_to)
        msg.set_content(str(body))
        raw = base64.urlsafe_b64encode(msg.as_bytes()).decode("ascii").rstrip("=")
        return self.api.request("POST", "users/me/messages/send",
                                json_body={"raw": raw})


class GitHubConnector:
    def __init__(self, **kwargs):
        self.api = ProviderAPI("github", **kwargs)

    def notifications(self, *, all=False, limit=30):
        return self.api.request("GET", "notifications", params={
            "all": "true" if all else "false",
            "per_page": max(1, min(int(limit), 100)),
        })

    def repositories(self, *, limit=30):
        return self.api.request("GET", "user/repos", params={
            "sort": "updated", "per_page": max(1, min(int(limit), 100)),
        })

    def star_repository(self, owner, repository):
        path = "user/starred/{}/{}".format(
            quote(str(owner), safe=""), quote(str(repository), safe="")
        )
        return self.api.request("PUT", path)


class RedditConnector:
    def __init__(self, **kwargs):
        self.api = ProviderAPI("reddit", **kwargs)

    def front_page(self, *, sort="hot", limit=25):
        if sort not in {"hot", "new", "top", "rising"}:
            raise ValueError("Unsupported Reddit feed sort.")
        return self.api.request("GET", sort + ".json", params={
            "limit": max(1, min(int(limit), 100)), "raw_json": 1,
        })


class YouTubeConnector:
    def __init__(self, **kwargs):
        self.api = ProviderAPI("youtube", **kwargs)

    def subscriptions(self, *, limit=25, page_token=None):
        params = {"part": "snippet,contentDetails", "mine": "true",
                  "maxResults": max(1, min(int(limit), 50))}
        if page_token:
            params["pageToken"] = str(page_token)
        return self.api.request("GET", "subscriptions", params=params)


class MetaPagesConnector:
    def __init__(self, **kwargs):
        self.api = ProviderAPI("meta", **kwargs)

    def pages(self):
        return self.api.request("GET", "me/accounts", params={"fields": "id,name,tasks"})


class LinkedInProfileConnector:
    def __init__(self, **kwargs):
        self.api = ProviderAPI("linkedin", **kwargs)

    def profile(self):
        return self.api.request("GET", "userinfo")
