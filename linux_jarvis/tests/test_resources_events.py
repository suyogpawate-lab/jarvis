import asyncio
from jarvis_core.events import EventBus
from jarvis_core.resources import ResourceGovernor

def test_event_bus():
    async def run():
        bus=EventBus(); got=[]
        async def handler(event): got.append(event["payload"]["x"])
        bus.subscribe("sample",handler)
        await bus.publish("sample",{"x":7})
        assert got==[7]
    asyncio.run(run())

def test_resource_snapshot_shape():
    s=ResourceGovernor().snapshot()
    assert s.ram_total_mb>0
    assert 0<=s.ram_percent<=100
    assert isinstance(s.local_llm_allowed,bool)
