package com.example.voice

import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

/**
 * Exact Kotlin port + Android STT phonetic-hardened wake-word & conversation exit filter
 * for JARVIS (`voice/wakeword.py` & `voice/listener.py`).
 */
object WakeWordFilter {

    private val GREETING_PREFIXES = setOf("hey", "hi", "ok", "okay", "yo", "hello", "oye", "ay")

    // High-precision Android SpeechRecognizer phonetic variants for "Jarvis" across accents
    private val JARVIS_VARIANTS = setOf(
        "jarvis", "jervis", "jarves", "jarvas", "jarvus", "jarviss",
        "javis", "jarvish", "charvis", "garvis", "darvis", "jarvice",
        "jarviz", "jarwis", "jarvies", "jarvus"
    )

    // Variants only accepted when directly preceded by a greeting ("Hey Travis" / "Hey service")
    private val GREETED_JARVIS_VARIANTS = setOf("travis", "service", "jarv", "jarvi", "chavez")

    private val CONVERSATION_EXIT_PHRASES = setOf(
        "stop",
        "stop listening",
        "stop jarvis",
        "cancel",
        "never mind",
        "nevermind",
        "that's all",
        "thats all",
        "that is all",
        "all done",
        "i'm done",
        "im done",
        "go to sleep",
        "sleep",
        "standby",
        "go standby",
        "goodbye",
        "good bye",
        "bye",
        "bye jarvis",
        "goodbye jarvis",
        "goodnight",
        "good night",
        "dismiss",
        "end conversation",
        "thank you that's all",
        "thanks that's all",
        "thank you jarvis bye",
        "nothing else",
        "no thanks"
    )

    fun containsWakeWord(text: String, wakeWord: String = "jarvis"): Boolean {
        if (text.isBlank()) return false
        val target = wakeWord.trim().lowercase(Locale.US).ifEmpty { "jarvis" }
        val tokens = tokenize(text)
        if (tokens.isEmpty()) return false

        // Spelled / split forms like "j a r v i s" or "jar vis"
        val joined = tokens.joinToString("")
        if (joined.contains(target)) return true

        val isDefaultJarvis = target == "jarvis"
        for (i in tokens.indices) {
            val tok = tokens[i]
            val prev = if (i > 0) tokens[i - 1] else ""
            if (tok == target || tok == "${target}s") return true
            if (isDefaultJarvis) {
                if (tok in JARVIS_VARIANTS) return true
                if (prev in GREETING_PREFIXES && tok in GREETED_JARVIS_VARIANTS) return true
                if (tok.length in 5..8 && levenshtein(tok, "jarvis") <= 1) return true
            } else {
                if (target.length >= 5 && tok.length in (target.length - 1)..(target.length + 1) &&
                    levenshtein(tok, target) <= 1
                ) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * Inspects ALL N-best hypotheses from Android SpeechRecognizer (up to 5) and returns
     * the first hypothesis containing the wake word.
     */
    fun findBestWakeHypothesis(hypotheses: List<String>, wakeWord: String = "jarvis"): String? {
        return hypotheses
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && containsWakeWord(it, wakeWord) }
    }

    /**
     * Strips leading wake phrase (including phonetic variants and optional greeting)
     * so inline commands like "Hey Jervis open YouTube" cleanly become "open YouTube".
     */
    fun cleanWakePhrase(text: String, wakeWord: String = "jarvis"): String {
        val raw = text.trim()
        if (raw.isEmpty()) return ""
        val target = wakeWord.trim().lowercase(Locale.US).ifEmpty { "jarvis" }

        val words = raw.split(Regex("""\s+""")).toMutableList()
        if (words.isEmpty()) return ""

        // Strip optional leading greeting if followed by wake word
        val firstClean = cleanToken(words[0])
        if (words.size >= 2 && firstClean in GREETING_PREFIXES) {
            val secondClean = cleanToken(words[1])
            if (isWakeToken(secondClean, target, hadGreeting = true)) {
                return words.drop(2).joinToString(" ").trimStart(',', '.', ':', ';', '!', '?', '-', ' ')
            }
        }
        if (isWakeToken(firstClean, target, hadGreeting = false)) {
            return words.drop(1).joinToString(" ").trimStart(',', '.', ':', ';', '!', '?', '-', ' ')
        }

        // Also handle "jar vis <cmd>" split into two tokens
        if (words.size >= 2 && target == "jarvis" && (firstClean + cleanToken(words[1])) == "jarvis") {
            return words.drop(2).joinToString(" ").trimStart(',', '.', ':', ';', '!', '?', '-', ' ')
        }
        if (words.size >= 3 && target == "jarvis" && firstClean in GREETING_PREFIXES &&
            (cleanToken(words[1]) + cleanToken(words[2])) == "jarvis"
        ) {
            return words.drop(3).joinToString(" ").trimStart(',', '.', ':', ';', '!', '?', '-', ' ')
        }

        // Fallback regex strip if wake word appears inside a leading clause
        val leadingRegex = Regex(
            """^\s*(?:(?:hey|hi|ok|okay|yo|hello)\s+)?${Regex.escape(target)}[\s,.:;!?-]*""",
            RegexOption.IGNORE_CASE
        )
        return leadingRegex.replace(raw, "").trim()
    }

    /**
     * Detects natural user phrases that end the 15-second voice conversation window early.
     */
    fun isConversationExitPhrase(text: String): Boolean {
        val normalized = tokenize(text).joinToString(" ")
        if (normalized.isEmpty()) return false
        if (normalized in CONVERSATION_EXIT_PHRASES) return true
        val tokenCount = normalized.split(' ').size
        if (tokenCount <= 4 && (normalized.startsWith("stop listening") || normalized.startsWith("go to sleep"))) {
            return true
        }
        return false
    }

    /**
     * Parses output from `./android-arm64/needle --model whistle.cact --audio <wav> --audio-language en`,
     * handling clean JSON or runtime log lines surrounding a JSON line (exact logic from voice/listener.py).
     */
    fun parseNeedleOutput(stdout: String): String {
        val trimmed = stdout.trim()
        if (trimmed.isEmpty()) return ""

        extractTextFromJson(trimmed)?.let { return it }

        for (line in trimmed.lines().asReversed()) {
            val candidate = line.trim()
            if (candidate.startsWith("{") && candidate.endsWith("}")) {
                extractTextFromJson(candidate)?.let { return it }
            }
        }

        return trimmed.lines()
            .map { it.trim() }
            .lastOrNull { line ->
                line.isNotEmpty() &&
                    !line.startsWith("[") &&
                    !line.startsWith("INFO", ignoreCase = true) &&
                    !line.startsWith("WARN", ignoreCase = true)
            }
            .orEmpty()
    }

    private fun isWakeToken(token: String, target: String, hadGreeting: Boolean): Boolean {
        if (token.isEmpty()) return false
        if (token == target || token == "${target}s") return true
        if (target == "jarvis") {
            if (token in JARVIS_VARIANTS) return true
            if (hadGreeting && token in GREETED_JARVIS_VARIANTS) return true
            if (token.length in 5..8 && levenshtein(token, "jarvis") <= 1) return true
        } else if (target.length >= 5 && token.length in (target.length - 1)..(target.length + 1)) {
            if (levenshtein(token, target) <= 1) return true
        }
        return false
    }

    private fun cleanToken(word: String): String =
        word.lowercase(Locale.US).replace(Regex("""[^a-z0-9]"""), "")

    private fun tokenize(text: String): List<String> =
        text.lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9\s]"""), " ")
            .trim()
            .split(Regex("""\s+"""))
            .filter { it.isNotEmpty() }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (abs(a.length - b.length) > 2) return 3
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[j] = min(min(dp[j] + 1, dp[j - 1] + 1), prev + cost)
                prev = temp
            }
        }
        return dp[b.length]
    }

    private fun extractTextFromJson(raw: String): String? {
        return runCatching {
            val obj = JSONObject(raw)
            val text = obj.optString("text", "")
                .ifBlank { obj.optString("transcript", "") }
                .ifBlank { obj.optString("result", "") }
            text.trim().takeIf { it.isNotEmpty() }
        }.getOrNull()
    }
}
