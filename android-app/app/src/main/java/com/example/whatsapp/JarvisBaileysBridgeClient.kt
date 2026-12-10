package com.example.whatsapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class BaileysIncomingMessage(
    val id: String,
    val jid: String,
    val chatName: String,
    val senderName: String,
    val text: String,
    val isGroup: Boolean,
    val fromMe: Boolean,
    val timestampMs: Long
)

data class BaileysGroupInfo(
    val jid: String,
    val name: String
)

data class BaileysChatMatch(
    val jid: String,
    val name: String,
    val isGroup: Boolean
)

/**
 * Pure-Kotlin direct client for a WhatsApp Baileys Bridge (HTTP + WebSocket) running
 * anywhere (cloud / VPS / LAN / local) — ZERO Termux required on Android.
 *
 * Compatible with `suyogpawate-lab/jarvis`'s Baileys bridge protocol as well as standard
 * `@whiskeysockets/baileys` REST/WS bridges:
 *  - `GET /status` (connected, linked phone/user, QR string, 8-digit pairing code)
 *  - `POST /pair` (`{ "phone": "+..." }` -> 8-digit WhatsApp Linked Devices code)
 *  - `GET /groups` (lists joined WhatsApp groups for 1-tap allowlist)
 *  - `WS /ws` + `GET /messages?since=<ms>` (real-time incoming DM & Group messages)
 *  - `POST /send` (`{ "jid": "...", "to": "...", "text": "...", "message": "..." }`)
 */
class JarvisBaileysBridgeClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun validateBridgeUrl(rawUrl: String): String {
        val clean = rawUrl.trim().trimEnd('/')
        require(clean.isNotEmpty()) { "Enter your Baileys Bridge URL (e.g. https://your-bridge.example.com or http://192.168.1.50:8765)." }
        val parsed = clean.toHttpUrlOrNull()
            ?: error("Invalid Baileys Bridge URL. Must start with http:// or https://")
        require(parsed.scheme == "http" || parsed.scheme == "https") {
            "Only http:// or https:// Baileys bridge URLs are allowed."
        }
        return clean
    }

    suspend fun fetchStatus(rawBaseUrl: String, authToken: String): Result<BaileysBridgeStatus> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = validateBridgeUrl(rawBaseUrl)
                val body = getFirstSuccessful(base, authToken, listOf("/status", "/health", "/api/status"))
                val obj = JSONObject(body)
                val state = obj.optString("state")
                val connected = obj.optBoolean("connected", false) ||
                    obj.optBoolean("ready", false) ||
                    state.equals("open", ignoreCase = true) ||
                    obj.optString("status").equals("connected", ignoreCase = true)
                val socketReady = obj.optBoolean(
                    "socketReady",
                    state.equals("connecting", ignoreCase = true) || state.equals("open", ignoreCase = true)
                )

                val userObj = obj.optJSONObject("user") ?: obj.optJSONObject("me")
                val linkedAccount = userObj?.optString("name")?.ifBlank { userObj.optString("id") }
                    ?: obj.optString("phone").ifBlank { obj.optString("jid") }

                val qrRaw = obj.optString("qr").ifBlank { obj.optString("qrCode") }
                val pairingCode = obj.optString("pairingCode").ifBlank { obj.optString("code") }
                val message = when {
                    connected && linkedAccount.isNotBlank() -> "Linked ($linkedAccount) · Auto-reply active"
                    connected -> "Baileys connected · Auto-reply active"
                    pairingCode.isNotBlank() -> "Enter pairing code $pairingCode in WhatsApp → Linked Devices"
                    qrRaw.isNotBlank() -> "Bridge waiting for QR / Linked Devices pairing"
                    else -> obj.optString("message").ifBlank { "Bridge reachable — link WhatsApp device" }
                }

                BaileysBridgeStatus(
                    serviceRunning = true,
                    connected = connected,
                    linkedAccount = linkedAccount,
                    pairingCode = pairingCode,
                    qrRaw = qrRaw,
                    statusMessage = message,
                    lastSyncedMs = System.currentTimeMillis(),
                    socketReady = socketReady
                )
            }
        }

    suspend fun requestPairingCode(
        rawBaseUrl: String,
        authToken: String,
        phoneNumber: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBridgeUrl(rawBaseUrl)
            val digits = phoneNumber.replace(Regex("[^0-9]"), "")
            require(digits.length in 8..16) { "Enter your WhatsApp phone number with country code." }
            val payload = JSONObject().put("phone", digits).put("phoneNumber", digits).toString()
            val requestBuilder = Request.Builder()
                .url("$base/pair")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("Accept", "application/json")
                .header("User-Agent", "JARVIS-Android/1.0")
            if (authToken.isNotBlank()) {
                requestBuilder.header("Authorization", "Bearer $authToken")
                requestBuilder.header("X-Bridge-Token", authToken)
            }
            client.newCall(requestBuilder.build()).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                val obj = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
                if (!response.isSuccessful || !obj.optBoolean("ok", response.isSuccessful)) {
                    error(obj.optString("error").ifBlank { "Pairing request failed (HTTP ${response.code})." })
                }
                val code = obj.optString("pairingCode")
                    .ifBlank { obj.optString("code") }
                    .ifBlank { obj.optString("pairing_code") }
                require(code.isNotBlank()) { "Baileys returned an empty pairing code." }
                code
            }
        }
    }

    suspend fun fetchGroups(rawBaseUrl: String, authToken: String): Result<List<BaileysGroupInfo>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = validateBridgeUrl(rawBaseUrl)
                val raw = getFirstSuccessful(base, authToken, listOf("/groups", "/api/groups", "/chats"))
                val out = mutableListOf<BaileysGroupInfo>()
                val arr = if (raw.trimStart().startsWith("[")) {
                    JSONArray(raw)
                } else {
                    val obj = JSONObject(raw)
                    obj.optJSONArray("groups") ?: obj.optJSONArray("chats") ?: JSONArray()
                }
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val jid = item.optString("jid").ifBlank { item.optString("id") }
                    val isGroup = item.optBoolean("isGroup", false) || jid.endsWith("@g.us")
                    if (!isGroup && arr.length() > 0 && jid.isNotBlank() && !jid.endsWith("@g.us")) continue
                    val name = item.optString("subject")
                        .ifBlank { item.optString("name") }
                        .ifBlank { item.optString("title") }
                        .trim()
                    if (name.isNotBlank()) {
                        out.add(BaileysGroupInfo(jid = jid, name = name))
                    }
                }
                out
            }
        }

    suspend fun findChatByName(
        rawBaseUrl: String,
        authToken: String,
        query: String
    ): BaileysChatMatch? = withContext(Dispatchers.IO) {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return@withContext null
        runCatching {
            val base = validateBridgeUrl(rawBaseUrl)
            val candidates = mutableListOf<BaileysChatMatch>()
            val endpoints = listOf("/chats", "/contacts", "/groups", "/api/chats", "/api/contacts")
            for (path in endpoints) {
                val raw = runCatching { getFirstSuccessful(base, authToken, listOf(path)) }.getOrNull() ?: continue
                val arr = runCatching {
                    if (raw.trimStart().startsWith("[")) {
                        JSONArray(raw)
                    } else {
                        val obj = JSONObject(raw)
                        obj.optJSONArray("chats")
                            ?: obj.optJSONArray("contacts")
                            ?: obj.optJSONArray("groups")
                            ?: obj.optJSONArray("data")
                            ?: JSONArray()
                    }
                }.getOrNull() ?: continue

                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val jid = item.optString("jid")
                        .ifBlank { item.optString("id") }
                        .ifBlank { item.optString("remoteJid") }
                        .trim()
                    if (jid.isBlank() || jid == "status@broadcast") continue
                    val name = item.optString("name")
                        .ifBlank { item.optString("subject") }
                        .ifBlank { item.optString("pushName") }
                        .ifBlank { item.optString("notify") }
                        .ifBlank { item.optString("title") }
                        .ifBlank { jid.substringBefore("@") }
                        .trim()
                    if (name.isBlank()) continue
                    val isGroup = item.optBoolean("isGroup", false) || jid.endsWith("@g.us")
                    WhatsAppAutoReplyBus.cacheBaileysChatJid(name, jid)
                    candidates.add(BaileysChatMatch(jid = jid, name = name, isGroup = isGroup))
                }
            }
            // Prefer exact match, then startsWith, then contains
            candidates.firstOrNull { it.name.equals(needle, ignoreCase = true) }
                ?: candidates.firstOrNull { it.name.lowercase().startsWith(needle) }
                ?: candidates.firstOrNull { it.name.lowercase().contains(needle) || needle.contains(it.name.lowercase()) }
        }.getOrNull()
    }

    suspend fun pollMessages(
        rawBaseUrl: String,
        authToken: String,
        sinceMs: Long
    ): Result<List<BaileysIncomingMessage>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBridgeUrl(rawBaseUrl)
            val raw = getFirstSuccessful(
                base,
                authToken,
                listOf(
                    "/messages?since=$sinceMs",
                    "/events?since=$sinceMs",
                    "/messages/unread"
                )
            )
            parseMessagesPayload(raw)
        }
    }

    suspend fun fetchChatHistory(
        rawBaseUrl: String,
        authToken: String,
        jid: String,
        limit: Int = 10
    ): List<WhatsAppContextTurn> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBridgeUrl(rawBaseUrl)
            val encodedJid = java.net.URLEncoder.encode(jid, "UTF-8")
            val raw = getFirstSuccessful(
                base,
                authToken,
                listOf(
                    "/history?chat=$encodedJid&limit=$limit",
                    "/messages?jid=$encodedJid&limit=$limit",
                    "/api/messages?jid=$encodedJid&limit=$limit"
                )
            )
            parseMessagesPayload(raw).map { m ->
                WhatsAppContextTurn(
                    sender = if (m.fromMe) "You" else m.senderName,
                    text = m.text,
                    isOutgoing = m.fromMe,
                    timestampMs = m.timestampMs
                )
            }
        }.getOrDefault(emptyList())
    }

    suspend fun sendMessage(
        rawBaseUrl: String,
        authToken: String,
        jid: String,
        text: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validateBridgeUrl(rawBaseUrl)
            require(jid.isNotBlank()) { "Missing WhatsApp recipient JID." }
            require(text.isNotBlank()) { "Reply text cannot be empty." }

            val payload = JSONObject()
                .put("jid", jid)
                .put("to", jid)
                .put("text", text)
                .put("message", text)
                .toString()

            postFirstSuccessful(base, authToken, listOf("/send", "/api/send", "/messages/send"), payload)
            Unit
        }
    }


    suspend fun acknowledgeMessages(
        rawBaseUrl: String,
        authToken: String,
        messageIds: List<String>
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val ids = messageIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (ids.isEmpty()) return@runCatching
            val payload = JSONObject().put("ids", JSONArray(ids)).toString()
            postFirstSuccessful(
                validateBridgeUrl(rawBaseUrl),
                authToken,
                listOf("/messages/ack"),
                payload
            )
            Unit
        }
    }

    fun openEventWebSocket(
        rawBaseUrl: String,
        authToken: String,
        onConnected: () -> Unit,
        onMessage: (BaileysIncomingMessage) -> Unit,
        onStatusEvent: (JSONObject) -> Unit,
        onClosed: (String) -> Unit
    ): WebSocket? {
        val base = runCatching { validateBridgeUrl(rawBaseUrl) }.getOrNull() ?: return null
        val wsUrl = when {
            base.startsWith("https://") -> "wss://${base.removePrefix("https://")}/ws"
            base.startsWith("http://") -> "ws://${base.removePrefix("http://")}/ws"
            else -> return null
        }

        val reqBuilder = Request.Builder()
            .url(wsUrl)
            .header("User-Agent", "JARVIS-Android/1.0")
        if (authToken.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer $authToken")
            reqBuilder.header("X-Bridge-Token", authToken)
        }

        return client.newWebSocket(reqBuilder.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                onConnected()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching {
                    val obj = JSONObject(text)
                    val type = obj.optString("type").lowercase()
                    when {
                        type == "status" || obj.has("qr") || obj.has("pairingCode") -> onStatusEvent(obj)
                        obj.has("messages") -> parseMessagesPayload(text).forEach(onMessage)
                        else -> parseSingleMessage(obj)?.let(onMessage)
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                onClosed(t.message ?: "WebSocket disconnected")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                onClosed(reason.ifBlank { "Closed ($code)" })
            }
        })
    }

    private fun parseMessagesPayload(raw: String): List<BaileysIncomingMessage> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val arr = if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
        } else {
            val obj = JSONObject(trimmed)
            obj.optJSONArray("messages")
                ?: obj.optJSONArray("events")
                ?: obj.optJSONArray("data")
                ?: JSONArray()
        }
        val list = mutableListOf<BaileysIncomingMessage>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            parseSingleMessage(item)?.let(list::add)
        }
        return list
    }

    private fun parseSingleMessage(obj: JSONObject): BaileysIncomingMessage? {
        val inner = obj.optJSONObject("data") ?: obj
        val text = inner.optString("text")
            .ifBlank { inner.optString("body") }
            .ifBlank { inner.optString("message") }
            .trim()
        if (text.isBlank()) return null

        val jid = inner.optString("jid")
            .ifBlank { inner.optString("chatJid") }
            .ifBlank { inner.optString("remoteJid") }
            .ifBlank { inner.optString("from") }
            .ifBlank { inner.optString("altJid") }
            .trim()
        if (jid.isBlank() || jid == "status@broadcast") return null

        val fromMe = inner.optBoolean("fromMe", false)
        val isGroup = inner.optBoolean("isGroup", false) || jid.endsWith("@g.us")
        val chatName = inner.optString("chatName")
            .ifBlank { inner.optString("groupName") }
            .ifBlank { inner.optString("subject") }
            .ifBlank { inner.optString("pushName") }
            .ifBlank { jid.substringBefore("@") }
            .trim()
        val senderName = inner.optString("senderName")
            .ifBlank { inner.optString("pushName") }
            .ifBlank { inner.optString("participant").substringBefore("@") }
            .ifBlank { inner.optString("senderJid").substringBefore("@") }
            .ifBlank { chatName }
            .trim()

        val rawTs = if (inner.has("timestampMs")) {
            inner.optLong("timestampMs", System.currentTimeMillis())
        } else {
            inner.optLong("timestamp", System.currentTimeMillis())
        }
        val tsMs = if (rawTs < 10_000_000_000L) rawTs * 1000L else rawTs
        val id = inner.optString("id").ifBlank { "${jid}_${tsMs}_${text.hashCode()}" }

        if (chatName.isNotBlank()) {
            WhatsAppAutoReplyBus.cacheBaileysChatJid(chatName, jid)
        }
        if (!isGroup && senderName.isNotBlank()) {
            WhatsAppAutoReplyBus.cacheBaileysChatJid(senderName, jid)
        }

        return BaileysIncomingMessage(
            id = id,
            jid = jid,
            chatName = chatName,
            senderName = senderName,
            text = text,
            isGroup = isGroup,
            fromMe = fromMe,
            timestampMs = tsMs
        )
    }

    private fun getFirstSuccessful(baseUrl: String, authToken: String, paths: List<String>): String {
        var lastError: String? = null
        for (path in paths) {
            val reqBuilder = Request.Builder()
                .url("$baseUrl$path")
                .get()
                .header("Accept", "application/json")
                .header("User-Agent", "JARVIS-Android/1.0")
            if (authToken.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $authToken")
                reqBuilder.header("X-Bridge-Token", authToken)
            }
            val resp = runCatching { client.newCall(reqBuilder.build()).execute() }.getOrElse { err ->
                lastError = err.message
                continue
            }
            resp.use {
                if (it.isSuccessful) {
                    return it.body?.string().orEmpty()
                }
                if (it.code == 401 || it.code == 403) {
                    error("Baileys Bridge unauthorized (HTTP ${it.code}). Check your Bridge Auth Token.")
                }
                lastError = "HTTP ${it.code} at $path"
            }
        }
        error("Could not reach Baileys Bridge ($lastError).")
    }

    private fun postFirstSuccessful(
        baseUrl: String,
        authToken: String,
        paths: List<String>,
        jsonBody: String
    ): String {
        var lastError: String? = null
        val mediaType = "application/json; charset=utf-8".toMediaType()
        for (path in paths) {
            val reqBuilder = Request.Builder()
                .url("$baseUrl$path")
                .post(jsonBody.toRequestBody(mediaType))
                .header("Accept", "application/json")
                .header("User-Agent", "JARVIS-Android/1.0")
            if (authToken.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $authToken")
                reqBuilder.header("X-Bridge-Token", authToken)
            }
            val resp = runCatching { client.newCall(reqBuilder.build()).execute() }.getOrElse { err ->
                lastError = err.message
                continue
            }
            resp.use {
                if (it.isSuccessful) {
                    return it.body?.string().orEmpty()
                }
                if (it.code == 401 || it.code == 403) {
                    error("Baileys Bridge unauthorized (HTTP ${it.code}). Check your Bridge Auth Token.")
                }
                lastError = "HTTP ${it.code} at $path"
            }
        }
        error("Baileys Bridge request failed ($lastError).")
    }
}
