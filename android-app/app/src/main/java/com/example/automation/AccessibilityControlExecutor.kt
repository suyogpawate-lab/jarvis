package com.example.automation

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import dev.jarvis.screencast.ControlAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Native loopback client for JARVIS's Android AccessibilityService.
 * Exposes structured snapshots/actions for the closed-loop screen planner.
 */
class AccessibilityControlExecutor(context: Context) {
    private val appContext = context.applicationContext

    fun isAccessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(
            appContext.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        val expected = ComponentName(appContext, ControlAccessibilityService::class.java)
            .flattenToString()
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    suspend fun snapshot(): Result<JSONObject> = withContext(Dispatchers.IO) {
        runCatching { send(JSONObject().put("action", "snapshot")) }
    }

    suspend fun executeAction(request: JSONObject): Result<JSONObject> = withContext(Dispatchers.IO) {
        runCatching {
            validate(request)
            send(request)
        }
    }

    suspend fun tryHandle(rawInput: String): Result<String>? = withContext(Dispatchers.IO) {
        val request = parse(rawInput.trim()) ?: return@withContext null
        runCatching { execute(request) }
    }

    fun parseExplicitAction(rawInput: String): JSONObject? = parse(rawInput.trim())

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
            val hasTargetClause = Regex("""\s+(?:into|in|on)\s+(?:the\s+)?(?:search|text|input|message|chat|field|box|bar)\b""", RegexOption.IGNORE_CASE)
                .containsMatchIn(text)
            if (!hasTargetClause && text.isNotEmpty() && text.length <= 2000) {
                return JSONObject().put("action", "type").put("text", text)
            }
        }
        return null
    }

    private fun validate(request: JSONObject) {
        val action = request.optString("action").lowercase()
        require(action in setOf("tap", "swipe", "type", "back", "home", "recents", "notifications", "snapshot", "click_element")) {
            "Unsupported screen action."
        }
        fun coordinate(key: String) {
            val value = request.opt(key)
            require(value is Number && value.toInt() in 0..10000) { "$key must be between 0 and 10000." }
        }
        when (action) {
            "tap" -> { coordinate("x"); coordinate("y") }
            "swipe" -> {
                listOf("x1", "y1", "x2", "y2").forEach(::coordinate)
                require(request.optInt("duration_ms", 350) in 80..1500) { "Swipe duration must be between 80 and 1500 ms." }
            }
            "click_element" -> require(request.optInt("element_index", -1) in 0..249) { "Invalid accessibility element index." }
            "type" -> require(request.optString("text").isNotEmpty() && request.optString("text").length <= 2000) {
                "Text must contain 1 to 2000 characters."
            }
        }
    }

    private fun execute(request: JSONObject): String {
        val result = send(request)
        if (request.optString("action") == "snapshot") {
            return "Screen accessibility snapshot:\n" + result.toString(2).take(12000)
        }
        return "Screen action '${request.optString("action")}' completed."
    }

    private fun send(request: JSONObject): JSONObject {
        check(isAccessibilityEnabled()) {
            "JARVIS Accessibility Service is not enabled. Open Android Accessibility settings and enable J.A.R.V.I.S."
        }
        val socket = Socket()
        return socket.use { client ->
            client.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 21341), 2500)
            client.soTimeout = 12000
            val writer = BufferedWriter(client.getOutputStream().writer(Charsets.UTF_8))
            writer.write(request.toString())
            writer.newLine()
            writer.flush()

            val response = BufferedReader(client.getInputStream().reader(Charsets.UTF_8)).readLine()
                ?: error("The AccessibilityService closed without a response.")
            val result = JSONObject(response)
            if (!result.optBoolean("ok", false)) {
                error(result.optString("error").ifBlank { "Android rejected the screen action." })
            }
            result
        }
    }
}
