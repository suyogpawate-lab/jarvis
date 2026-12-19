"""Pytest conftest to map all internal modules directly to jarvis.py."""
import sys
import os
import importlib.util
import types

_jarvis_py_path = os.path.join(os.path.dirname(__file__), "jarvis.py")
_spec = importlib.util.spec_from_file_location("jarvis", _jarvis_py_path)
jarvis = importlib.util.module_from_spec(_spec)
sys.modules["jarvis"] = jarvis
_spec.loader.exec_module(jarvis)

class MonolithModuleShim(types.ModuleType):
    def __getattr__(self, name):
        main_mod = sys.modules.get("jarvis")
        if main_mod and hasattr(main_mod, name):
            return getattr(main_mod, name)
        raise AttributeError(f"Monolith module shim has no attribute '{name}'")

_MODULE_NAMES = [
    "intelligence", "messaging", "agents", "automation", "voice", "security",
    "osint", "social", "search", "monitoring", "routing", "screen_cast",
    "knowledge_hub", "workers", "web", "whatsapp", "android", "integrations", "skills", "lib",
    "tools", "memory", "core", "auto_update", "jarvis_env", "search.search_hub", "search.deep_search",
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
    "voice.wake_responses",
    "monitoring.alert_monitor", "monitoring.terminal_background_logging", "monitoring.doctor", "monitoring.health_manager", "monitoring.notification_watcher",
    "security.command_guard", "security.native_oauth",
    "android.command_guard", "android.app_aliases", "android.termux_float",
    "screen_cast.receiver", "screen_cast.perception", "screen_cast.screen_cast",
    "knowledge_hub.knowledge_hub", "knowledge_hub.app", "workers.autonomous_worker",
    "tools.registry", "tools.mcp_client", "tools.skills", "memory.chat_history", "memory.storage", "memory.manager",
    "integrations.background", "integrations.oauth", "integrations.providers", "integrations.webhooks",
    "workspace.manager", "skills.multi_install", "core.core", "core.discussion", "core.temporal_context",
    "voice.kitten_audio", "voice.kitten_misaki", "voice.onnx_provider_policy", "voice.spoken", "voice.tts_manager", "voice.listener", "monitoring.token_meter",
    "auto_update"
]

for name in _MODULE_NAMES:
    if name not in sys.modules:
        sys.modules[name] = MonolithModuleShim(name)

sys.modules["jarvis_env"] = jarvis
