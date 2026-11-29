"""Command-line account connection manager for native provider OAuth.

Run: python -m integrations list
     python -m integrations connect github
     python -m integrations refresh github
     python -m integrations disconnect github
"""
import argparse
import os
import shutil
import subprocess
import threading
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.parse import parse_qs, urlparse

from .oauth import TokenStore
from .providers import PROVIDERS, ProviderRegistry


def _open_url(url):
    opener = shutil.which("termux-open-url")
    if opener:
        subprocess.Popen([opener, url], stdout=subprocess.DEVNULL,
                         stderr=subprocess.DEVNULL, start_new_session=True)
        return
    print("Open this authorization URL in your browser:\n" + url)


def connect(provider):
    registry = ProviderRegistry()
    oauth = registry.oauth(provider)
    flow = oauth.begin()
    callback = urlparse(registry.redirect_uri)
    if callback.scheme != "http" or callback.hostname not in ("127.0.0.1", "localhost"):
        raise ValueError("OAuth callback must use loopback HTTP for this local flow.")
    result = {}
    finished = threading.Event()

    class CallbackHandler(BaseHTTPRequestHandler):
        def do_GET(self):
            query = parse_qs(urlparse(self.path).query)
            result["code"] = (query.get("code") or [""])[0]
            result["state"] = (query.get("state") or [""])[0]
            result["error"] = (query.get("error") or [""])[0]
            self.send_response(200 if result["code"] else 400)
            self.send_header("Content-Type", "text/plain; charset=utf-8")
            self.end_headers()
            self.wfile.write(
                b"JARVIS account authorization received. You may return to Termux."
                if result["code"] else
                b"JARVIS authorization was not completed. Return to Termux."
            )
            finished.set()

        def log_message(self, *_args):
            return

    server = HTTPServer((callback.hostname, callback.port or 80), CallbackHandler)
    if callback.path not in ("", "/"):
        original = CallbackHandler.do_GET

        def do_get(self):
            if urlparse(self.path).path != callback.path:
                self.send_error(404)
                return
            original(self)
        CallbackHandler.do_GET = do_get
    server.timeout = 1
    _open_url(flow["authorization_url"])
    print("Waiting for provider authorization callback (10 minutes)...")
    try:
        for _ in range(600):
            server.handle_request()
            if finished.is_set():
                break
        if not finished.is_set():
            raise TimeoutError("OAuth callback timed out; start the connection again.")
        if result.get("error"):
            raise PermissionError("Provider denied authorization: " + result["error"])
        status = oauth.complete(code=result.get("code"), state=result.get("state"))
        print("Connected:", status["provider"])
    finally:
        server.server_close()


def main():
    parser = argparse.ArgumentParser(description="JARVIS native app connections")
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("list")
    connect_parser = sub.add_parser("connect")
    connect_parser.add_argument("provider", choices=sorted(PROVIDERS))
    refresh_parser = sub.add_parser("refresh")
    refresh_parser.add_argument("provider", choices=sorted(PROVIDERS))
    disconnect_parser = sub.add_parser("disconnect")
    disconnect_parser.add_argument("provider", choices=sorted(PROVIDERS))
    args = parser.parse_args()
    store = TokenStore()
    if args.command == "list":
        for row in ProviderRegistry(token_store=store).list():
            print("{provider}: {state}".format(
                provider=row["provider"],
                state=("connected" if row["connected"] else
                       "configured" if row["configured"] else "needs developer credentials")))
        return
    if args.command == "connect":
        connect(args.provider)
    elif args.command == "refresh":
        oauth = ProviderRegistry(token_store=store).oauth(args.provider)
        print(oauth.refresh())
    elif args.command == "disconnect":
        print("Disconnected." if store.delete(args.provider) else "No saved connection.")


if __name__ == "__main__":
    main()
