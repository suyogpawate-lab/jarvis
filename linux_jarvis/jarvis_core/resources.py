"""Admission controller; advisory only. Enforce whole-stack limits with systemd cgroups."""
from dataclasses import dataclass
import psutil

@dataclass
class ResourceSnapshot:
    ram_total_mb: int
    ram_available_mb: int
    ram_percent: float
    cpu_percent: float
    vision_allowed: bool
    browser_allowed: bool
    local_llm_allowed: bool

class ResourceGovernor:
    def __init__(self, reserve_mb: int = 1200, max_ram_percent: float = 82.0):
        self.reserve_mb = reserve_mb
        self.max_ram_percent = max_ram_percent
    def snapshot(self) -> ResourceSnapshot:
        mem = psutil.virtual_memory()
        cpu = psutil.cpu_percent(interval=0.1)
        headroom = mem.available / 1048576
        safe = headroom >= self.reserve_mb and mem.percent < self.max_ram_percent
        return ResourceSnapshot(
            ram_total_mb=round(mem.total/1048576),
            ram_available_mb=round(headroom), ram_percent=mem.percent, cpu_percent=cpu,
            vision_allowed=safe and cpu < 88,
            browser_allowed=safe and cpu < 92,
            local_llm_allowed=headroom >= max(700, self.reserve_mb - 300) and mem.percent < 90)
    def require(self, workload: str) -> ResourceSnapshot:
        s = self.snapshot()
        allowed = {"vision":s.vision_allowed,"browser":s.browser_allowed,"local_llm":s.local_llm_allowed}
        if workload not in allowed: raise ValueError("Unknown workload")
        if not allowed[workload]: raise MemoryError(f"{workload} denied by resource governor; RAM available {s.ram_available_mb} MB")
        return s
