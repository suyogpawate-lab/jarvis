"""Small asyncio in-process pub/sub bus. Unix-socket transport can be added by adapters."""
import asyncio
from collections import defaultdict
from typing import Any, Awaitable, Callable

Handler = Callable[[dict[str, Any]], Awaitable[None]]

class EventBus:
    def __init__(self):
        self._subs: dict[str, list[Handler]] = defaultdict(list)
    def subscribe(self, topic: str, handler: Handler) -> None:
        self._subs[topic].append(handler)
    async def publish(self, topic: str, payload: dict[str, Any] | None = None) -> None:
        event = {"topic": topic, "payload": payload or {}}
        handlers = list(self._subs.get(topic, ())) + list(self._subs.get("*", ()))
        if handlers:
            await asyncio.gather(*(h(event) for h in handlers), return_exceptions=True)
