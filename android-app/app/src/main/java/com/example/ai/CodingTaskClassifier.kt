package com.example.ai

/**
 * Determines whether an incoming command is a coding / shell / repository task
 * that should be routed to Termux, versus a standalone conversational, voice,
 * memory, or Android intent/automation task handled natively inside the app.
 */
object CodingTaskClassifier {

    private val EXPLICIT_TERMUX_PREFIXES = listOf(
        "/exec", "/code", "/termux", "/bg", "/sh", "$ ", "bash ", "sh ", "pkg ", "apt ", "pip ", "git ",
        "python ", "python3 ", "node ", "npm ", "npx ", "gradle ", "cargo ", "rustc ", "gcc ", "clang ",
        "pytest", "adb ", "ssh ", "curl ", "wget ", "ls ", "cat ", "grep ", "find ", "cd ", "mkdir ",
        "chmod ", "chown ", "ps ", "kill ", "pkill ", "tail ", "head ", "vim ", "nano "
    )

    private val CODING_INTENT_REGEX = Regex(
        """\b(code|coding|script|compile|build\s+(?:the\s+)?(?:app|project|apk|gradle)|debug|refactor|unit\s+test|pytest|git\s+(?:status|diff|pull|push|commit|clone|log|branch)|pull\s+request|repo|repository|terminal|shell|termux|python\s+file|kotlin\s+file|install\s+package|pip\s+install|pkg\s+install|run\s+script|edit\s+file|fix\s+(?:the\s+)?bug\s+in|~/jarvis|jarvis_ui|jarvis_http_bridge)\b""",
        RegexOption.IGNORE_CASE
    )

    fun isCodingOrTermuxTask(input: String): Boolean {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase()

        if (EXPLICIT_TERMUX_PREFIXES.any { lower.startsWith(it) }) {
            return true
        }
        return CODING_INTENT_REGEX.containsMatchIn(lower)
    }

    fun stripExplicitPrefix(input: String): String {
        val trimmed = input.trim()
        return when {
            trimmed.startsWith("/code ", ignoreCase = true) -> trimmed.substring(6).trim()
            trimmed.startsWith("/termux ", ignoreCase = true) -> trimmed.substring(8).trim()
            trimmed.startsWith("/exec ", ignoreCase = true) -> trimmed.substring(6).trim()
            trimmed.startsWith("$ ") -> trimmed.substring(2).trim()
            else -> trimmed
        }
    }
}
