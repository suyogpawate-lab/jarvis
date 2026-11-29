"""Register native provider API tools in JARVIS's Groq tool loop.

Only bounded read operations are exposed here. Mutating actions continue to use
the existing explicit-action and approval paths instead of generic API writes.
"""
from tools.registry import registry
from .connectors import (
    GmailConnector, GitHubConnector, RedditConnector,
    YouTubeConnector, MetaPagesConnector, LinkedInProfileConnector,
)
from .providers import ProviderRegistry


def _object(properties=None, required=None):
    return {"type": "object", "properties": properties or {},
            "required": required or [], "additionalProperties": False}


def _limit(args):
    return max(1, min(int(args.get("limit", 20)), 50))


def register():
    tools = [
        ("native_connections_status", "List direct OAuth provider connection state. Never returns credentials.",
         _object(), lambda _a: {"ok": True, "providers": ProviderRegistry().list()}),
        ("native_gmail_list", "List Gmail message IDs matching a Gmail search query. Requires a connected Google account with Gmail read scope.",
         _object({"query": {"type": "string", "maxLength": 300},
                  "limit": {"type": "integer", "minimum": 1, "maximum": 50}}),
         lambda a: {"ok": True, "messages": GmailConnector().list_messages(
             query=a.get("query", ""), limit=_limit(a))}),
        ("native_gmail_get", "Read one Gmail message by its provider message ID. Requires Gmail read scope.",
         _object({"message_id": {"type": "string", "minLength": 1, "maxLength": 200},
                  "format": {"type": "string", "enum": ["minimal", "metadata", "full"]}},
                 ["message_id"]),
         lambda a: {"ok": True, "message": GmailConnector().get_message(
             a["message_id"], format=a.get("format", "full"))}),
        ("native_github_notifications", "Read recent GitHub notifications for the connected account.",
         _object({"limit": {"type": "integer", "minimum": 1, "maximum": 50}}),
         lambda a: {"ok": True, "notifications": GitHubConnector().notifications(
             limit=_limit(a))}),
        ("native_reddit_feed", "Read the connected Reddit account's front-page feed. Adult posts are not requested.",
         _object({"sort": {"type": "string", "enum": ["hot", "new", "top", "rising"]},
                  "limit": {"type": "integer", "minimum": 1, "maximum": 50}}),
         lambda a: {"ok": True, "feed": RedditConnector().front_page(
             sort=a.get("sort", "hot"), limit=_limit(a))}),
        ("native_youtube_subscriptions", "Read the connected YouTube account's subscriptions. Requires approved YouTube Data API scopes.",
         _object({"limit": {"type": "integer", "minimum": 1, "maximum": 50}}),
         lambda a: {"ok": True, "subscriptions": YouTubeConnector().subscriptions(
             limit=_limit(a))}),
        ("native_meta_pages", "List Facebook Pages available to the connected Meta account. Instagram access is limited by account type and approved permissions.",
         _object(), lambda _a: {"ok": True, "pages": MetaPagesConnector().pages()}),
        ("native_linkedin_profile", "Read the authenticated LinkedIn profile through the OpenID userinfo endpoint when the app has the required permission.",
         _object(), lambda _a: {"ok": True, "profile": LinkedInProfileConnector().profile()}),
    ]
    for name, description, schema, handler in tools:
        registry.register(name, description, schema, handler)
    return len(tools)
