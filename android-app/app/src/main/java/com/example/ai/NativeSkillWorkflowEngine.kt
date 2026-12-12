package com.example.ai

import org.json.JSONObject
import org.json.JSONArray

data class NativeSkillWorkflowStep(
    val action: String,
    val query: String = "",
    val platform: String = ""
)

data class NativeSkillWorkflow(
    val name: String,
    val steps: List<NativeSkillWorkflowStep>
)

/**
 * A deliberately non-Turing-complete skill format: bounded JSON steps, no code,
 * loops, shell, file paths, arbitrary URLs, or implicit write actions.
 */
class NativeSkillWorkflowEngine {
    fun parse(rawJson: String): Result<NativeSkillWorkflow> = runCatching {
        require(rawJson.length in 2..12_000) { "Workflow JSON must be 2–12,000 characters." }
        val root = JSONObject(rawJson)
        val name = root.optString("name").trim().take(80)
        require(name.isNotBlank()) { "Workflow name is required." }
        val array = root.optJSONArray("steps") ?: error("Workflow steps must be a JSON array.")
        require(array.length() in 1..8) { "A workflow must contain 1–8 steps." }
        val steps = (0 until array.length()).map { index ->
            val item = array.optJSONObject(index) ?: error("Step " + (index + 1) + " must be an object.")
            val action = item.optString("action").trim().lowercase()
            require(action in ALLOWED_ACTIONS) {
                "Unsupported action '$action'. Allowed actions: web_search, local_knowledge_search, social_read, device_status."
            }
            val query = item.optString("query").trim()
            val platform = item.optString("platform").trim().lowercase()
            when (action) {
                "web_search", "local_knowledge_search" ->
                    require(query.length in 2..400) { "Step " + (index + 1) + " requires a 2–400 character query." }
                "social_read" ->
                    require(platform in ALLOWED_PLATFORMS) { "social_read platform must be github, reddit, youtube, meta, or linkedin." }
                "device_status" -> Unit
            }
            NativeSkillWorkflowStep(action, query, platform)
        }
        NativeSkillWorkflow(name, steps)
    }

    companion object {
        private val ALLOWED_ACTIONS = setOf("web_search", "local_knowledge_search", "social_read", "device_status")
        private val ALLOWED_PLATFORMS = setOf("github", "reddit", "youtube", "meta", "linkedin")
    }
}
