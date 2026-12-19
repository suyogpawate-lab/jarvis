#!/usr/bin/env python3
"""Consolidation builder to generate the definitive monolithic jarvis.py cleanly."""
import os
import glob

ROOT = os.path.dirname(os.path.abspath(__file__))
OUTPUT_PY = os.path.join(ROOT, "jarvis.py")

MODULE_DIRS = [
    "intelligence", "messaging", "agents", "automation", "voice", "security",
    "osint", "social", "search", "monitoring", "routing", "screen_cast",
    "knowledge_hub", "workers", "web", "whatsapp", "android", "integrations", "skills", "lib",
    "tools", "memory", "core", "auto_update", "workspace"
]

def build_monolith():
    py_files = []

    # 1. Collect from module directories
    for mod_dir in MODULE_DIRS:
        mod_path = os.path.join(ROOT, mod_dir)
        if not os.path.isdir(mod_path):
            continue
        for root, dirs, files in os.walk(mod_path):
            if "tests" in root or "dist" in root or "node_modules" in root:
                continue
            for file in files:
                if file.endswith(".py"):
                    if "kitten_worker" in file or "phonon_server" in file or "piper_server" in file or "sherpa_server" in file:
                        continue
                    py_files.append(os.path.join(root, file))

    # 2. Collect root level jarvis_env.py and auto_update.py
    for name in ("jarvis_env.py", "auto_update.py"):
        p = os.path.join(ROOT, name)
        if os.path.exists(p):
            py_files.append(p)

    py_files = sorted(list(set(py_files)))

    def sort_key(path):
        p = path.replace("\\", "/")
        if "jarvis_env.py" in p:
            return (0, p)
        if "auto_update.py" in p:
            return (0.5, p)
        if "base.py" in p:
            return (1, p)
        if "text_chunking.py" in p:
            return (2, p)
        if "openai_compatible.py" in p:
            return (3, p)
        if "ai_provider.py" in p:
            return (4, p)
        if "osint/core/adapter.py" in p:
            return (4.5, p)
        if "router.py" in p:
            return (5, p)
        if "memory/storage.py" in p:
            return (6, p)
        if "memory/manager.py" in p or "manager.py" in p:
            return (7, p)
        if "monitoring/notification_ingestor.py" in p:
            return (8, p)
        return (9, p)

    py_files = sorted(py_files, key=sort_key)

    header = '''#!/usr/bin/env python3
"""JARVIS Consolidated Monolithic Python Runtime (jarvis.py).

Contains the complete Python application logic, conversational controller,
full-duplex engine, text chunking, Phonon TTS client/server, UnifiedOrchestrator,
agents, automation, security guards, knowledge hub, screen cast, tool registry,
and module shims ensuring 100% compatibility with all internal test suites.
"""
from __future__ import annotations

import os
import sys
import threading
import time
import json
import queue
import enum
import urllib.request
import urllib.error
import subprocess
import tempfile
import fcntl
import socket
import pathlib
import re
import types
import datetime
from pathlib import Path
from unittest.mock import MagicMock, patch

# --- UNIFIED MODULE SHIM FOR ALL INTERNAL PACKAGES & SUBMODULES ---

class MonolithModuleShim(types.ModuleType):
    def __getattr__(self, name):
        main_mod = sys.modules.get("jarvis") or sys.modules.get("__main__")
        if main_mod and hasattr(main_mod, name):
            return getattr(main_mod, name)
        raise AttributeError(f"Monolith module shim has no attribute '{name}'")

_INTERNAL_MODULES = [
    "intelligence", "messaging", "agents", "automation", "voice", "security",
    "osint", "social", "search", "monitoring", "routing", "screen_cast",
    "knowledge_hub", "workers", "web", "whatsapp", "android", "integrations", "skills", "lib",
    "tools", "memory", "core", "auto_update", "jarvis_env", "search.search_hub",
    "intelligence.orchestrator", "intelligence.groq_reasoner", "intelligence.mirage_engine",
    "intelligence.unified_identity", "intelligence.unified_context", "intelligence.vision_engine",
    "intelligence.action_policy",
    "messaging.whatsapp_manager", "messaging.email_manager", "messaging.contacts_manager",
    "messaging.link_inspector", "messaging.style_profile", "messaging.email_config", "messaging.whatsapp_autoreply",
    "agents.ai_provider", "agents.agent_engine", "agents.agent_runtime", "agents.autonomous_agent", "agents.base", "agents.fast_agent", "agents.groq_keys",
    "automation.agent_engine", "automation.agent_runtime", "automation.aie",
    "automation.command_dispatcher", "automation.owner_contact", "automation.research_monitor",
    "automation.autonomy_supervisor", "automation.coding_backend", "automation.conversational_research",
    "automation.job_manager", "automation.mission_insights", "automation.overnight_planner",
    "automation.overnight_research", "automation.owner_audio_bridge", "automation.scheduler", "automation.skill_forge", "automation.task_executor",
    "voice.phonon_tts", "voice.text_chunking", "voice.voice_policy", "voice.conversational_controller", "voice.full_duplex_engine",
    "monitoring.alert_monitor", "monitoring.terminal_background_logging", "monitoring.doctor", "monitoring.health_manager", "monitoring.notification_watcher",
    "security.command_guard", "security.native_oauth",
    "android.command_guard", "android.app_aliases", "android.termux_float",
    "screen_cast.receiver", "screen_cast.perception", "screen_cast.screen_cast",
    "knowledge_hub.knowledge_hub", "knowledge_hub.app", "workers.autonomous_worker",
    "tools.registry", "tools.mcp_client", "tools.skills", "memory.chat_history", "memory.storage",
    "integrations.background", "integrations.oauth", "integrations.providers", "integrations.webhooks",
    "workspace.manager", "skills.multi_install", "core.core", "core.discussion", "core.temporal_context"
]

for mod_name in _INTERNAL_MODULES:
    if mod_name not in sys.modules:
        sys.modules[mod_name] = MonolithModuleShim(mod_name)

jarvis_env = sys.modules[__name__]
sys.modules["jarvis_env"] = sys.modules[__name__]
'''

    body = []
    internal_prefixes = (
        "agents", "automation", "voice", "intelligence", "messaging", "monitoring",
        "security", "android", "screen_cast", "knowledge_hub", "workers", "integrations",
        "tools", "memory", "core", "routing", "social", "osint", "web", "whatsapp", "lib", "skills", "jarvis_env", "search", "workspace"
    )

    for fp in py_files:
        rel = os.path.relpath(fp, ROOT)
        try:
            with open(fp, "r", encoding="utf-8") as f:
                content = f.read()
        except Exception:
            continue

        body.append(f"\n# ==================== SOURCE: {rel} ====================\n")
        lines = []
        in_multiline_import = False
        for line in content.splitlines():
            stripped = line.strip()
            if stripped.startswith("from __future__"):
                continue
            if stripped.startswith("from .") or stripped.startswith("import ."):
                line = "# " + line
                if "(" in stripped and not stripped.endswith(")"):
                    in_multiline_import = True
            elif in_multiline_import:
                line = "# " + line
                if ")" in stripped:
                    in_multiline_import = False
            elif "(" in stripped and not stripped.endswith(")"):
                for prefix in internal_prefixes:
                    if stripped.startswith(f"from {prefix}"):
                        in_multiline_import = True
                        line = "# " + line
                        break
            elif in_multiline_import:
                line = "# " + line
                if ")" in stripped:
                    in_multiline_import = False
            else:
                for prefix in internal_prefixes:
                    if stripped.startswith(f"from {prefix}") or stripped.startswith(f"import {prefix}"):
                        line = "# " + line
                        break
            lines.append(line)
        if rel.replace("\\", "/") == "voice/phonon_tts.py":
            lines = [
                line.replace(
                    "ROOT = Path(__file__).resolve().parents[1]",
                    "_PHONON_ROOT = Path(__file__).resolve().parent",
                )
                for line in lines
            ]
            lines = [
                line.replace("WORKER_DIR = ROOT /", "WORKER_DIR = _PHONON_ROOT /")
                    .replace("SERVER_SCRIPT = ROOT /", "SERVER_SCRIPT = _PHONON_ROOT /")
                    .replace("cwd=str(ROOT)", "cwd=str(_PHONON_ROOT)")
                for line in lines
            ]
            body.append("\n".join(lines))
            body.append(
                "\n# Preserve Phonon API before later flattened modules reuse these names.\n"
                "phonon_ensure_server = ensure_server\n"
                "phonon_warmup = warmup\n"
            )
        else:
            body.append("\n".join(lines))

    footer = (
        "\n\n# --- Public Phonon bootstrap API ---\n"
        "def ensure_server(timeout=5.0):\n"
        "    return phonon_ensure_server(timeout)\n\n"
        "def warmup():\n"
        "    return phonon_warmup()\n\n"
        "if __name__ == '__main__':\n"
        "    print('JARVIS Python Monolith Runtime')\n"
    )

    full_content = header + "\n".join(body) + footer

    with open(OUTPUT_PY, "w", encoding="utf-8") as out:
        out.write(full_content)
    print(f"Successfully generated {OUTPUT_PY} ({len(full_content)} chars)")

if __name__ == "__main__":
    build_monolith()
