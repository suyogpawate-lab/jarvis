package com.example.network

import com.example.model.ChatMessage
import com.example.model.JarvisPresenceState
import com.example.model.JarvisThemeId
import com.example.model.PendingApproval
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

data class JarvisWebSnapshot(
    val state: JarvisPresenceState,
    val busy: Boolean,
    val reply: String,
    val replyTimestamp: Double,
    val theme: JarvisThemeId?,
    val usageSummary: String,
    val pending: List<PendingApproval>
)

data class BridgeHealthResponse(
    val ok: Boolean,
    val service: String,
    val status: String,
    val screenStreamPort: Int,
    val screenControlPort: Int
)

/**
 * Real localhost HTTP & SSE client targeting the exact endpoints exposed by
 * suyogpawate-lab/jarvis running in Termux:
 *  - jarvis_web.py on http://127.0.0.1:8765 (/, /events, /api/history, /api/chat, /api/theme, /api/clear, /api/decide)
 *  - jarvis_http_bridge.py on http://127.0.0.1:21339 (/health, /chat, /control)
 *  - OmniRoute daemon on 127.0.0.1:20128
 *  - Knowledge Hub on 127.0.0.1:8766
 */
class JarvisLocalClient {

    private val shortClient = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private val sseClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var cachedWebToken: String? = null

    fun hasWebToken(): Boolean = !cachedWebToken.isNullOrBlank()

    fun clearToken() {
        cachedWebToken = null
    }

    suspend fun probeTcpPort(port: Int, timeoutMs: Int = 450): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
                true
            }
        }.getOrDefault(false)
    }

    /**
     * Fetches GET http://127.0.0.1:<webPort>/ and parses the per-run X-Token embedded by jarvis_web.py:
     *   const TH=...,ORDER=...,TOKEN="<token>";
     */
    suspend fun acquireWebToken(webPort: Int): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("http://127.0.0.1:$webPort/")
                .get()
                .build()
            shortClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("jarvis_web.py returned HTTP ${resp.code}")
                }
                val html = resp.body?.string().orEmpty()
                val match = TOKEN_REGEX.find(html)
                    ?: error("Could not extract X-Token from jarvis_web.py page")
                val token = match.groupValues[1]
                cachedWebToken = token
                token
            }
        }
    }

    suspend fun checkBridgeHealth(bridgePort: Int): Result<BridgeHealthResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("http://127.0.0.1:$bridgePort/health")
                .get()
                .build()
            shortClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val json = JSONObject(resp.body?.string().orEmpty())
                BridgeHealthResponse(
                    ok = json.optBoolean("ok", false),
                    service = json.optString("service", "JARVIS"),
                    status = json.optString("status", "unknown"),
                    screenStreamPort = json.optInt("screen_stream_port", 21340),
                    screenControlPort = json.optInt("screen_control_port", 21341)
                )
            }
        }
    }

    suspend fun fetchWebHistory(webPort: Int): Result<List<ChatMessage>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("http://127.0.0.1:$webPort/api/history")
                .get()
                .build()
            shortClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val json = JSONObject(resp.body?.string().orEmpty())
                val arr = json.optJSONArray("msgs") ?: JSONArray()
                buildList {
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val id = item.optInt("id", i + 1)
                        val role = item.optString("role", "assistant")
                        val text = item.optString("text", "")
                        val tsSec = item.optDouble("t", System.currentTimeMillis() / 1000.0)
                        if (text.isNotBlank()) {
                            add(
                                ChatMessage(
                                    id = "web_$id",
                                    role = role,
                                    text = text,
                                    timestampMs = (tsSec * 1000.0).toLong(),
                                    transport = "web:$webPort"
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    suspend fun sendWebChat(webPort: Int, text: String): Result<String> = withContext(Dispatchers.IO) {
        postToWebApi(webPort, "/api/chat", JSONObject().put("text", text)).map { body ->
            JSONObject(body).optString("result", "ok")
        }
    }

    suspend fun setWebTheme(webPort: Int, theme: JarvisThemeId): Result<Boolean> = withContext(Dispatchers.IO) {
        postToWebApi(webPort, "/api/theme", JSONObject().put("name", theme.wireName)).map { body ->
            JSONObject(body).optBoolean("ok", false)
        }
    }

    suspend fun clearWebHistory(webPort: Int): Result<Boolean> = withContext(Dispatchers.IO) {
        postToWebApi(webPort, "/api/clear", JSONObject()).map { body ->
            JSONObject(body).optBoolean("ok", true)
        }
    }

    suspend fun decidePending(webPort: Int, kind: String, code: String, approve: Boolean): Result<String> =
        withContext(Dispatchers.IO) {
            val payload = JSONObject()
                .put("kind", kind)
                .put("code", code)
                .put("action", if (approve) "approve" else "deny")
            postToWebApi(webPort, "/api/decide", payload).map { body ->
                JSONObject(body).optString("result", "ok")
            }
        }

    /**
     * Sends a command directly to jarvis_http_bridge.py POST http://127.0.0.1:<bridgePort>/chat
     * which returns {"ok": true, "response": "..."}.
     */
    suspend fun sendHttpBridgeCommand(bridgePort: Int, command: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject().put("command", command).toString().toRequestBody(JSON_MEDIA)
            val req = Request.Builder()
                .url("http://127.0.0.1:$bridgePort/chat")
                .post(body)
                .build()
            shortClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errMsg = runCatching { JSONObject(raw).optString("error", raw) }.getOrDefault(raw)
                    error("HTTP ${resp.code}: $errMsg")
                }
                val json = JSONObject(raw)
                if (!json.optBoolean("ok", true)) {
                    error(json.optString("error", "Bridge returned ok=false"))
                }
                json.optString("response", raw).trim()
            }
        }
    }

    /**
     * Streams real-time SSE frames from jarvis_web.py GET http://127.0.0.1:<webPort>/events
     * until cancelled or the connection drops.
     */
    suspend fun streamEvents(
        webPort: Int,
        onConnected: () -> Unit,
        onSnapshot: (JarvisWebSnapshot, String) -> Unit
    ) = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("http://127.0.0.1:$webPort/events")
            .header("Accept", "text/event-stream")
            .get()
            .build()

        sseClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("SSE HTTP ${resp.code}")
            onConnected()
            val body = resp.body ?: error("Empty SSE stream")
            BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8)).use { reader ->
                while (currentCoroutineContext().isActive) {
                    val line = reader.readLine() ?: break
                    if (line.startsWith("data:")) {
                        val jsonText = line.removePrefix("data:").trim()
                        if (jsonText.isNotEmpty()) {
                            parseSnapshot(jsonText)?.let { snap ->
                                onSnapshot(snap, jsonText)
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun postToWebApi(webPort: Int, path: String, payload: JSONObject): Result<String> {
        var token = cachedWebToken
        if (token.isNullOrBlank()) {
            val acquired = acquireWebToken(webPort)
            if (acquired.isFailure) return Result.failure(acquired.exceptionOrNull()!!)
            token = acquired.getOrThrow()
        }
        return runCatching {
            executeWebPost(webPort, path, payload, token)
        }.recoverCatching { firstError ->
            if (firstError.message?.contains("403") == true) {
                val refreshed = acquireWebToken(webPort).getOrThrow()
                executeWebPost(webPort, path, payload, refreshed)
            } else {
                throw firstError
            }
        }
    }

    private fun executeWebPost(webPort: Int, path: String, payload: JSONObject, token: String): String {
        val req = Request.Builder()
            .url("http://127.0.0.1:$webPort$path")
            .header("X-Token", token)
            .header("Origin", "http://127.0.0.1:$webPort")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        shortClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}: $raw")
            return raw
        }
    }

    private fun parseSnapshot(jsonText: String): JarvisWebSnapshot? {
        return runCatching {
            val obj = JSONObject(jsonText)
            val pendingList = buildList {
                val arr = obj.optJSONArray("pending") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val p = arr.optJSONObject(i) ?: continue
                    add(
                        PendingApproval(
                            kind = p.optString("kind", "action"),
                            code = p.optString("code", ""),
                            summary = p.optString("label", p.optString("text", p.optString("summary", "Pending approval")))
                        )
                    )
                }
            }
            val usageObj = obj.optJSONObject("usage")
            val usageText = if (usageObj != null) {
                val total = usageObj.optLong("total_tokens", usageObj.optLong("tokens", 0L))
                val model = usageObj.optString("model", "")
                when {
                    model.isNotBlank() && total > 0 -> "$model · ${total} tok"
                    total > 0 -> "$total tok"
                    else -> usageObj.optString("label", "")
                }
            } else {
                obj.optString("usage", "")
            }

            JarvisWebSnapshot(
                state = JarvisPresenceState.fromWire(obj.optString("state", "standby")),
                busy = obj.optBoolean("busy", false),
                reply = obj.optString("reply", ""),
                replyTimestamp = obj.optDouble("reply_t", 0.0),
                theme = obj.optString("theme", "").takeIf { it.isNotBlank() }?.let { JarvisThemeId.fromWire(it) },
                usageSummary = usageText,
                pending = pendingList
            )
        }.getOrNull()
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val TOKEN_REGEX = Regex("""TOKEN\s*=\s*"([^"]+)"""")
    }
}
