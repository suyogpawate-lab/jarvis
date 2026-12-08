package com.example.voice

import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Pure Kotlin English text-to-IPA phonemizer — zero Python, zero espeak-ng, zero Termux.
 *
 * Uses the Misaki CMU English dictionary (`g2p/cmu_misaki_us.json`, ~125k entries) downloaded once
 * from KittenML, plus number/abbreviation normalization and deterministic letter-to-IPA fallback
 * for OOV words.
 *
 * Outputs:
 *  - Misaki IPA directly for KittenTTS 2 Pico & Kokoro-82M
 *  - Standard eSpeak/Piper IPA via `toPiperIpa()` for Sherpa & Piper VITS ONNX models
 */
class EnglishIpaPhonemizer {

    @Volatile
    private var lexicon: Map<String, String>? = null

    private val loadLock = Any()

    fun ensureLoaded(lexiconFile: File?) {
        if (lexicon != null) return
        if (lexiconFile == null || !lexiconFile.isFile) return
        synchronized(loadLock) {
            if (lexicon != null) return
            runCatching {
                val raw = lexiconFile.readText(Charsets.UTF_8)
                val json = JSONObject(raw)
                val map = HashMap<String, String>(json.length() + 128)
                val keys = json.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = json.optString(k, "")
                    if (v.isNotEmpty()) map[k.lowercase(Locale.US)] = v
                }
                // High-priority JARVIS domain overrides matching kitten_tts.py & tts_manager.py
                map["jarvis"] = "ˈʤɑɹvɪs"
                map["j.a.r.v.i.s."] = "ˈʤɑɹvɪs"
                map["termux"] = "tˈɜɹmʌks"
                map["groq"] = "ɡɹˈɑk"
                map["kokoro"] = "kOkˈɔɹO"
                map["onnx"] = "ˈɑnɪks"
                map["tts"] = "tˈitˈiˈɛs"
                map["stt"] = "ˈɛstˈitˈi"
                map["api"] = "ˈApˈiˈI"
                map["ai"] = "ˈAˈI"
                map["wifi"] = "wˈIfˈI"
                map["wi-fi"] = "wˈIfˈI"
                lexicon = map
            }
        }
    }

    /**
     * Converts raw English text to Misaki IPA (compatible with KittenTTS 2 Pico & Kokoro-82M).
     */
    fun toMisakiIpa(rawText: String, lexiconFile: File? = null): String {
        ensureLoaded(lexiconFile)
        val normalized = normalizeEnglish(rawText)
        if (normalized.isBlank()) return ""

        val dict = lexicon
        val out = StringBuilder()
        val tokenRegex = Regex("([A-Za-z]+(?:'[A-Za-z]+)?)|([.,!?;:—…\\-\"()])|(\\s+)")

        for (match in tokenRegex.findAll(normalized)) {
            val word = match.groups[1]?.value
            val punct = match.groups[2]?.value
            val space = match.groups[3]?.value

            when {
                word != null -> {
                    val lower = word.lowercase(Locale.US)
                    val ipa = lookupWord(lower, dict) ?: fallbackWordToMisakiIpa(lower)
                    if (out.isNotEmpty() && out.last() != ' ' && out.last() != '(' && out.last() != '"') {
                        out.append(' ')
                    }
                    out.append(ipa)
                }

                punct != null -> {
                    out.append(punct)
                }

                space != null -> {
                    if (out.isNotEmpty() && out.last() != ' ') {
                        out.append(' ')
                    }
                }
            }
        }
        return out.toString().replace(Regex("\\s+"), " ").trim()
    }

    /**
     * Converts Misaki IPA to standard eSpeak/Piper IPA symbols used in `en_GB-alan-medium.onnx.json`
     * and `en_US-bryce-medium.onnx.json`.
     */
    fun toPiperIpa(rawText: String, lexiconFile: File? = null): String {
        val misaki = toMisakiIpa(rawText, lexiconFile)
        if (misaki.isEmpty()) return ""
        val sb = StringBuilder(misaki.length + 32)
        for (ch in misaki) {
            when (ch) {
                'A' -> sb.append("eɪ")
                'I' -> sb.append("aɪ")
                'O' -> sb.append("oʊ")
                'Q' -> sb.append("əʊ")
                'W' -> sb.append("aʊ")
                'Y' -> sb.append("ɔɪ")
                'T' -> sb.append("t")
                'ʤ' -> sb.append("dʒ")
                'ʧ' -> sb.append("tʃ")
                'ᵊ' -> sb.append("ə")
                'ᵻ' -> sb.append("ɪ")
                '—' -> sb.append(", ")
                '…' -> sb.append(".")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun lookupWord(lower: String, dict: Map<String, String>?): String? {
        if (dict == null) return null
        dict[lower]?.let { return it }

        // Handle simple plural / past / progressive inflections if base word is in dictionary
        if (lower.endsWith("'s") && lower.length > 2) {
            val base = lower.dropLast(2)
            dict[base]?.let { return it + pluralSuffixIpa(it) }
        }
        if (lower.endsWith("s") && lower.length > 3 && !lower.endsWith("ss")) {
            val base = lower.dropLast(1)
            dict[base]?.let { return it + pluralSuffixIpa(it) }
        }
        if (lower.endsWith("ed") && lower.length > 4) {
            val base = lower.dropLast(2)
            dict[base]?.let { return it + "d" }
            dict[base + "e"]?.let { return it + "d" }
        }
        if (lower.endsWith("ing") && lower.length > 5) {
            val base = lower.dropLast(3)
            dict[base]?.let { return it + "ɪŋ" }
            dict[base + "e"]?.let { return it + "ɪŋ" }
        }
        return null
    }

    private fun pluralSuffixIpa(stemIpa: String): String {
        val last = stemIpa.lastOrNull() ?: return "z"
        return when (last) {
            's', 'z', 'ʃ', 'ʒ', 'ʧ', 'ʤ' -> "ɪz"
            'p', 't', 'k', 'f', 'θ' -> "s"
            else -> "z"
        }
    }

    /**
     * Exact spoken-text cleanup from `voice/tts.py`, `voice/kitten_tts.py`, and `voice/spoken.py`.
     */
    fun normalizeEnglish(raw: String): String {
        var text = raw
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("`([^`]*)`"), "$1")
            .replace(Regex("\\[([^\\]]+)\\]\\([^)]*\\)"), "$1")
            .replace(Regex("[*_#~^|]"), "")
            .replace("—", ", ")
            .replace("--", ", ")
            .replace("&", " and ")
            .replace("%", " percent")
            .replace(Regex(",\\s*(sir)\\b", RegexOption.IGNORE_CASE), " $1")
            .replace(Regex("\\bJ\\.A\\.R\\.V\\.I\\.S\\.?", RegexOption.IGNORE_CASE), "Jarvis")
            .replace(Regex("\\bMr\\.", RegexOption.IGNORE_CASE), "Mister")
            .replace(Regex("\\bMrs\\.", RegexOption.IGNORE_CASE), "Missus")
            .replace(Regex("\\bDr\\.", RegexOption.IGNORE_CASE), "Doctor")
            .replace(Regex("\\bSt\\.", RegexOption.IGNORE_CASE), "Saint")
            .replace(Regex("\\bvs\\.", RegexOption.IGNORE_CASE), "versus")
            .replace(Regex("\\be\\.g\\.", RegexOption.IGNORE_CASE), "for example")
            .replace(Regex("\\bi\\.e\\.", RegexOption.IGNORE_CASE), "that is")
            .replace(Regex("\\b(\\d{1,2}):(\\d{2})\\b")) { m ->
                val h = m.groupValues[1].toIntOrNull() ?: 0
                val min = m.groupValues[2].toIntOrNull() ?: 0
                when {
                    min == 0 -> numberToWords(h)
                    min < 10 -> "${numberToWords(h)} oh ${numberToWords(min)}"
                    else -> "${numberToWords(h)} ${numberToWords(min)}"
                }
            }
            .replace(Regex("\\b(\\d+)\\.(\\d+)\\b")) { m ->
                val whole = m.groupValues[1].toIntOrNull()?.let { numberToWords(it) } ?: m.groupValues[1]
                val frac = m.groupValues[2].map { digitWord(it) }.joinToString(" ")
                "$whole point $frac"
            }
            .replace(Regex("\\b\\d{1,5}\\b")) { m ->
                val n = m.value.toIntOrNull()
                if (n != null && n <= 99999) numberToWords(n) else m.value.map { digitWord(it) }.joinToString(" ")
            }

        text = text.replace(Regex("\\s+"), " ").trim()
        return text
    }

    private fun digitWord(c: Char): String = when (c) {
        '0' -> "zero"
        '1' -> "one"
        '2' -> "two"
        '3' -> "three"
        '4' -> "four"
        '5' -> "five"
        '6' -> "six"
        '7' -> "seven"
        '8' -> "eight"
        '9' -> "nine"
        else -> ""
    }

    private fun numberToWords(n: Int): String {
        if (n == 0) return "zero"
        val ones = arrayOf(
            "", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
            "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
            "seventeen", "eighteen", "nineteen"
        )
        val tens = arrayOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")

        fun underThousand(x: Int): String = buildString {
            var rem = x
            if (rem >= 100) {
                append(ones[rem / 100]).append(" hundred")
                rem %= 100
                if (rem > 0) append(' ')
            }
            if (rem >= 20) {
                append(tens[rem / 10])
                rem %= 10
                if (rem > 0) append(' ').append(ones[rem])
            } else if (rem > 0) {
                append(ones[rem])
            }
        }

        if (n in 1900..2099) {
            val hi = n / 100
            val lo = n % 100
            return when {
                lo == 0 -> "${underThousand(hi)} hundred"
                lo < 10 -> "${underThousand(hi)} oh ${ones[lo]}"
                else -> "${underThousand(hi)} ${underThousand(lo)}"
            }
        }

        return if (n >= 1000) {
            val th = n / 1000
            val rest = n % 1000
            if (rest == 0) "${underThousand(th)} thousand"
            else "${underThousand(th)} thousand ${underThousand(rest)}"
        } else {
            underThousand(n)
        }
    }

    /**
     * Deterministic English grapheme-to-Misaki-IPA fallback for words absent from the CMU lexicon.
     */
    private fun fallbackWordToMisakiIpa(word: String): String {
        val sb = StringBuilder()
        var i = 0
        val len = word.length
        while (i < len) {
            val two = if (i + 1 < len) word.substring(i, i + 2) else ""
            val three = if (i + 2 < len) word.substring(i, i + 3) else ""
            when {
                three == "tion" || three == "tio" -> { sb.append("ʃən"); i += 3 }
                three == "igh" -> { sb.append("I"); i += 3 }
                two == "sh" -> { sb.append("ʃ"); i += 2 }
                two == "ch" -> { sb.append("ʧ"); i += 2 }
                two == "th" -> { sb.append("θ"); i += 2 }
                two == "ph" -> { sb.append("f"); i += 2 }
                two == "ng" -> { sb.append("ŋ"); i += 2 }
                two == "qu" -> { sb.append("kw"); i += 2 }
                two == "ck" -> { sb.append("k"); i += 2 }
                two == "ee" || two == "ea" -> { sb.append("i"); i += 2 }
                two == "oo" -> { sb.append("u"); i += 2 }
                two == "ou" || two == "ow" -> { sb.append("W"); i += 2 }
                two == "ai" || two == "ay" -> { sb.append("A"); i += 2 }
                two == "oi" || two == "oy" -> { sb.append("Y"); i += 2 }
                two == "ar" -> { sb.append("ɑɹ"); i += 2 }
                two == "er" || two == "ir" || two == "ur" -> { sb.append("ɜɹ"); i += 2 }
                two == "or" -> { sb.append("ɔɹ"); i += 2 }
                else -> {
                    when (val c = word[i]) {
                        'a' -> sb.append("æ")
                        'b' -> sb.append("b")
                        'c' -> sb.append(if (i + 1 < len && word[i + 1] in "eiy") "s" else "k")
                        'd' -> sb.append("d")
                        'e' -> if (i < len - 1 || len <= 2) sb.append("ɛ")
                        'f' -> sb.append("f")
                        'g' -> sb.append(if (i + 1 < len && word[i + 1] in "eiy") "ʤ" else "ɡ")
                        'h' -> sb.append("h")
                        'i' -> sb.append("ɪ")
                        'j' -> sb.append("ʤ")
                        'k' -> sb.append("k")
                        'l' -> sb.append("l")
                        'm' -> sb.append("m")
                        'n' -> sb.append("n")
                        'o' -> sb.append("ɑ")
                        'p' -> sb.append("p")
                        'q' -> sb.append("k")
                        'r' -> sb.append("ɹ")
                        's' -> sb.append("s")
                        't' -> sb.append("t")
                        'u' -> sb.append("ʌ")
                        'v' -> sb.append("v")
                        'w' -> sb.append("w")
                        'x' -> sb.append("ks")
                        'y' -> sb.append(if (i == 0) "j" else "i")
                        'z' -> sb.append("z")
                    }
                    i += 1
                }
            }
        }
        return sb.toString()
    }
}
