package com.example.automation

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.net.InetAddress
import java.net.Socket

/**
 * Executes explicit screen-control commands through JARVIS's enabled Android
 * AccessibilityService. Communication stays on loopback; no screen content
 * or control request is sent to an external service.
 */
class AccessibilityControlExecutor {

    suspend fun tryHandle(rawInput: String): Result<String>? = withContext(Dispatchers.IO) {
        val request = parse(rawInput.trim()) ?: return@withContext null
        runCatching { execute(request) }
    }

    private fun parse(input: String): JSONObject? {
        val lower = input.lowercase()
        if (lower in setOf("screen snapshot", "read screen", "read the screen", "what is on screen", "what's on screen")) {
            return JSONObject().put("action", "snapshot")
        }
        if (lower in setOf("press back", "go back", "navigate back", "screen back")) {
            return JSONObject().put("action", "back")
        }
        if (lower in setOf("press home", "go home", "screen home")) {
            return JSONObject().put("action", "home")
        }
        if (lower in setOf("open recents", "show recent apps", "press recents")) {
            return JSONObject().put("action", "recents")
        }
        if (lower in setOf("open notifications", "show notifications", "pull down notifications")) {
            return JSONObject().put("action", "notifications")
        }

        Regex("""^(?:tap|touch)(?:\s+at)?\s+(\d{1,5})\s*[, ]\s*(\d{1,5})$""", RegexOption.IGNORE_CASE)
            .matchEntire(input)?.let { m ->
                return JSONObject().put("action", "tap")
                    .put("x", m.groupValues[1].toInt())
                    .put("y", m.groupValues[2].toInt())
            }

        Regex("""^swipe\s+(\d{1,5})\s*[, ]\s*(\d{1,5})\s+(?:to|->)\s+(\d{1,5})\s*[, ]\s*(\d{1,5})(?:\s+(\d{1,4}))?$""", RegexOption.IGNORE_CASE)
            .matchEntire(input)?.let { m ->
                return JSONObject().put("action", "swipe")
                    .put("x1", m.groupValues[1].toInt())
                    .put("y1", m.groupValues[2].toInt())
                    .put("x2", m.groupValues[3].toInt())
                    .put("y2", m.groupValues[4].toInt())
                    .put("duration_ms", m.groupValues[5].toLongOrNull() ?: 350L)
            }

        Regex("""^click\s+element\s+(\d{1,3})$""", RegexOption.IGNORE_CASE)
            .matchEntire(input)?.let { m ->
                return JSONObject().put("action", "click_element")
                    .put("element_index", m.groupValues[1].toInt())
            }

        if (input.startsWith("type ", ignoreCase = true)) {
            val text = input.substringAfter(' ').trim()
            if (text.isNotEmpty() && text.length <= 2000) {
                return JSONObject().put("action", "type").put("text", text)
            }
        }
        return null
    }

    private fun execute(request: JSONObject): String {
        val socket = Socket()
        socket.use { client ->
            client.connect(java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), 21341), 900)
            client.soTimeout = 4000
            val writer = BufferedWriter(client.getOutputStream().writer(Charsets.UTF_8))
            writer.write(request.toString())
            writer.newLine()
            writer.flush()

            val response = BufferedReader(client.getInputStream().reader(Charsets.UTF_8)).readLine()
                ?: error("The screen-control service closed without a response.")
            val result = JSONObject(response)
            if (!result.optBoolean("ok", false)) {
                error(result.optString("error").ifBlank { "Android rejected the screen-control action." })
            }
            if (request.optString("action") == "snapshot") {
                return "Screen accessibility snapshot:\n" + result.toString(2).take(12000)
            }
            return "Screen action '" + request.optString("action") + "' completed."
        }
    }
}
