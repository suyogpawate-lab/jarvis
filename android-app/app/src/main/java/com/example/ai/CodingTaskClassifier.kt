package com.example.ai

/**
 * Identifies coding, shell-syntax, and repository questions that benefit from
 * code-oriented prompting. The app generates guidance through its configured
 * AI provider; it never executes commands in an external shell environment.
 */
object CodingTaskClassifier {

    private val EXPLICIT_CODING_PREFIXES = listOf(
        "/exec", "/code", "/bg", "/sh", "$ ", "bash ", "sh ", "pkg ", "apt ", "pip ", "git ",
        "python ", "python3 ", "node ", "npm ", "npx ", "gradle ", "cargo ", "rustc ", "gcc ", "clang ",
        "pytest", "adb ", "ssh ", "curl ", "wget ", "ls ", "cat ", "grep ", "find ", "cd ", "mkdir ",
        "chmod ", "chown ", "ps ", "kill ", "pkill ", "tail ", "head ", "vim ", "nano "
    )

    private val CODING_INTENT_REGEX = Regex(
        """\b(code|coding|script|compile|build\s+(?:the\s+)?(?:app|project|apk|gradle)|debug|refactor|unit\s+test|pytest|git\s+(?:status|diff|pull|push|commit|clone|log|branch)|pull\s+request|repo|repository|terminal|shell|python\s+file|kotlin\s+file|install\s+package|pip\s+install|pkg\s+install|run\s+script|edit\s+file|fix\s+(?:the\s+)?bug\s+in|~/jarvis|jarvis_ui|jarvis_http_bridge)\b""",
        RegexOption.IGNORE_CASE
    )

    fun isCodingTask(input: String): Boolean {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase()

        if (EXPLICIT_CODING_PREFIXES.any { lower.startsWith(it) }) {
            return true
        }
        return CODING_INTENT_REGEX.containsMatchIn(lower)
    }

    fun stripExplicitPrefix(input: String): String {
        val trimmed = input.trim()
        return when {
            trimmed.startsWith("/code ", ignoreCase = true) -> trimmed.substring(6).trim()
            trimmed.startsWith("/exec ", ignoreCase = true) -> trimmed.substring(6).trim()
            trimmed.startsWith("$ ") -> trimmed.substring(2).trim()
            else -> trimmed
        }
    }
}
