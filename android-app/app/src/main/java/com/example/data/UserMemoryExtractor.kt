package com.example.data

import java.util.Locale

data class ExtractedMemory(
    val scope: String,
    val text: String
)

data class CleanedAssistantOutput(
    val visibleText: String,
    val aiMemories: List<ExtractedMemory>
)

/**
 * Automatically captures permanent facts about the user from natural conversation
 * (so JARVIS remembers identity, preferences, contacts/numbers, routines, and project details
 * permanently without requiring manual `/remember` syntax every time).
 */
object UserMemoryExtractor {

    private val EXPLICIT_REMEMBER_REGEX = Regex(
        """^(?:please\s+)?(?:remember\s+(?:that\s+)?|don'?t\s+forget\s+(?:that\s+)?|keep\s+in\s+mind\s+(?:that\s+)?|save\s+(?:to\s+memory\s+)?(?:that\s+)?)(.{4,220})$""",
        RegexOption.IGNORE_CASE
    )

    private val CONTACT_NUMBER_REGEX = Regex(
        """(?:my\s+)?([a-zA-Z][a-zA-Z0-9 ._-]{1,28}?)(?:'s|\s+whatsapp|\s+phone)?\s+(?:whatsapp\s+)?(?:number|phone|contact)\s+(?:is|=)\s*([+\d][\d\s\-()]{6,18})""",
        RegexOption.IGNORE_CASE
    )

    private val PERSONAL_FACT_PATTERNS = listOf(
        Regex("""\bmy\s+name\s+is\s+([a-zA-Z][a-zA-Z .'-]{1,40})""", RegexOption.IGNORE_CASE) to "User's name is %s",
        Regex("""\bcall\s+me\s+([a-zA-Z][a-zA-Z .'-]{1,32})""", RegexOption.IGNORE_CASE) to "User prefers to be called %s",
        Regex("""\bi\s+(?:live|stay)\s+in\s+([a-zA-Z0-9 ,.'-]{2,50})""", RegexOption.IGNORE_CASE) to "User lives in %s",
        Regex("""\bi(?:'m|\s+am)\s+from\s+([a-zA-Z0-9 ,.'-]{2,50})""", RegexOption.IGNORE_CASE) to "User is from %s",
        Regex("""\bi\s+work\s+(?:at|for|as)\s+([^.!?\n]{3,70})""", RegexOption.IGNORE_CASE) to "User works %s",
        Regex("""\bi\s+(?:study|am\s+studying|major\s+in)\s+([^.!?\n]{3,70})""", RegexOption.IGNORE_CASE) to "User studies %s",
        Regex("""\bmy\s+birthday\s+is\s+(?:on\s+)?([^.!?\n]{3,45})""", RegexOption.IGNORE_CASE) to "User's birthday is %s",
        Regex("""\bmy\s+(?:favorite|favourite)\s+([a-zA-Z ]{2,25})\s+is\s+([^.!?\n]{2,60})""", RegexOption.IGNORE_CASE) to "User's favorite %s is %s",
        Regex("""\bi\s+prefer\s+([^.!?\n]{4,90})""", RegexOption.IGNORE_CASE) to "User prefers %s",
        Regex("""\bmy\s+email\s+(?:is|address\s+is)\s+([\w.+-]+@[\w.-]+\.[a-zA-Z]{2,})""", RegexOption.IGNORE_CASE) to "User's email is %s"
    )

    private val PROJECT_FACT_PATTERNS = listOf(
        Regex("""\bi(?:'m|\s+am)\s+(?:building|working\s+on|developing)\s+([^.!?\n]{4,100})""", RegexOption.IGNORE_CASE) to "User is working on %s",
        Regex("""\bmy\s+(?:project|app|repo|repository)\s+(?:is\s+(?:called\s+)?)?([^.!?\n]{3,90})""", RegexOption.IGNORE_CASE) to "User's project: %s"
    )

    private val AI_REMEMBER_TAG_REGEX = Regex(
        """\[REMEMBER\|(personal|project)\|([^\]]{3,220})]""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Checks if the user's message is an explicit natural-language memory request
     * (e.g. "remember that my exam is on Monday"). Returns the cleaned fact if so.
     */
    fun extractExplicitNaturalRemember(input: String): String? {
        val clean = input.trim()
        val match = EXPLICIT_REMEMBER_REGEX.find(clean) ?: return null
        val fact = match.groupValues[1].trim().trimEnd('.')
        return fact.takeIf { it.length >= 4 && !containsSecretMaterial(it) }
    }

    /**
     * Extracts durable personal/project/contact facts passively from normal user messages.
     */
    fun extractDurableFacts(input: String): List<ExtractedMemory> {
        val clean = input.trim()
        if (clean.length < 6 || clean.startsWith("/") || containsSecretMaterial(clean)) return emptyList()

        val found = mutableListOf<ExtractedMemory>()

        // Contact phone numbers shared casually (super helpful for "WhatsApp <name> ...")
        CONTACT_NUMBER_REGEX.findAll(clean).forEach { m ->
            val name = m.groupValues[1].trim()
            val digits = m.groupValues[2].trim()
            if (name.length in 2..30 && digits.count(Char::isDigit) in 7..15) {
                found.add(ExtractedMemory("personal", "$name's WhatsApp/phone number is $digits"))
            }
        }

        for ((regex, template) in PERSONAL_FACT_PATTERNS) {
            val match = regex.find(clean) ?: continue
            val formatted = if (match.groupValues.size >= 3) {
                String.format(Locale.US, template, match.groupValues[1].trim(), match.groupValues[2].trim())
            } else {
                String.format(Locale.US, template, match.groupValues[1].trim())
            }.trimEnd('.', ',', ';')
            if (formatted.length >= 8 && !containsSecretMaterial(formatted)) {
                found.add(ExtractedMemory("personal", formatted))
            }
        }

        for ((regex, template) in PROJECT_FACT_PATTERNS) {
            val match = regex.find(clean) ?: continue
            val value = match.groupValues[1].trim().trimEnd('.', ',', ';')
            if (value.length >= 4 && !containsSecretMaterial(value)) {
                found.add(ExtractedMemory("project", String.format(Locale.US, template, value)))
            }
        }

        return found.distinctBy { it.text.lowercase(Locale.US) }.take(4)
    }

    /**
     * Extracts and strips hidden `[REMEMBER|scope|fact]` directives from the AI's reply
     * so they are saved permanently without cluttering what the user sees or hears.
     */
    fun parseAndStripAiMemoryTags(rawReply: String): CleanedAssistantOutput {
        val extracted = mutableListOf<ExtractedMemory>()
        AI_REMEMBER_TAG_REGEX.findAll(rawReply).forEach { match ->
            val scope = match.groupValues[1].trim().lowercase(Locale.US)
            val fact = match.groupValues[2].trim()
            if (fact.length >= 4 && !containsSecretMaterial(fact)) {
                extracted.add(ExtractedMemory(scope, fact))
            }
        }
        val visible = AI_REMEMBER_TAG_REGEX.replace(rawReply, "")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
        return CleanedAssistantOutput(
            visibleText = visible.ifBlank { rawReply.trim() },
            aiMemories = extracted.distinctBy { it.text.lowercase(Locale.US) }
        )
    }

    private fun containsSecretMaterial(text: String): Boolean {
        val lower = text.lowercase(Locale.US)
        return Regex("""\b(password|passcode|api key|secret key|otp|cvv|pin number|gsk_[a-z0-9]|sk-[a-z0-9]|ghp_[a-z0-9])\b""")
            .containsMatchIn(lower)
    }
}
