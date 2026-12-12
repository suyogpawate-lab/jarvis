package com.example.integrations

import android.content.Context
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.TimeUnit

data class NativeMcpServer(val name: String, val endpoint: String)

/** Restricted remote MCP Streamable-HTTP client; never launches local processes or accepts stdio commands. */
class NativeMcpHttpClient(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("jarvis_mcp_servers", Context.MODE_PRIVATE)
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(18, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                InetAddress.getAllByName(hostname).toList().also { addresses ->
                    require(addresses.isNotEmpty() && addresses.all(::isPublicAddress)) {
                        "MCP server resolved to a private, local, or otherwise restricted address."
                    }
                }
        })
        .build()

    @Synchronized
    fun register(name: String, endpoint: String): Result<String> = runCatching {
        val cleanName = name.trim().lowercase()
        require(cleanName.matches(Regex("[a-z0-9][a-z0-9._-]{1,39}"))) { "Server name must be 2–40 simple characters." }
        val uri = validateEndpoint(endpoint)
        val current = readServers().toMutableList()
        require(current.none { it.name == cleanName }) { "An MCP server named '" + cleanName + "' is already registered." }
        current.add(NativeMcpServer(cleanName, uri.toString()))
        prefs.edit().putString(KEY_SERVERS, encodeServers(current).toString()).apply()
        "Registered remote MCP server '" + cleanName + "' at " + uri.host + ". Only HTTPS Streamable-HTTP is supported; no local process is launched."
    }

    @Synchronized
    fun remove(name: String): Boolean {
        val current = readServers()
        val updated = current.filterNot { it.name.equals(name.trim(), true) }
        if (updated.size == current.size) return false
        prefs.edit().putString(KEY_SERVERS, encodeServers(updated).toString()).apply()
        return true
    }

    fun servers(): List<NativeMcpServer> = readServers()

    suspend fun listTools(serverName: String): Result<JSONArray> = runCatching {
        val server = findServer(serverName)
        val session = initialize(server)
        rpc(server, session, "tools/list", JSONObject()).optJSONObject("result")?.optJSONArray("tools") ?: JSONArray()
    }

    suspend fun callTool(serverName: String, toolName: String, arguments: JSONObject): Result<JSONObject> = runCatching {
        val server = findServer(serverName)
        require(toolName.matches(Regex("[A-Za-z0-9_.-]{1,100}"))) { "Invalid MCP tool name." }
        val session = initialize(server)
        val result = rpc(server, session, "tools/call", JSONObject().put("name", toolName).put("arguments", arguments))
        val payload = result.optJSONObject("result") ?: error("MCP server returned no tool result.")
        require(!payload.optBoolean("isError", false)) {
            payload.optJSONArray("content")?.let(::contentText)?.ifBlank { "MCP tool returned an error." } ?: "MCP tool returned an error."
        }
        payload
    }

    private fun initialize(server: NativeMcpServer): String {
        val init = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "initialize")
            .put("params", JSONObject()
                .put("protocolVersion", "2025-03-26")
                .put("capabilities", JSONObject())
                .put("clientInfo", JSONObject().put("name", "JARVIS Android").put("version", "1.0")))
        val response = post(server, init, null)
        require(response.first.optJSONObject("result") != null) { "MCP initialization failed." }
        val session = response.second
        post(server, JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized"), session)
        return session
    }

    private fun rpc(server: NativeMcpServer, session: String, method: String, params: JSONObject): JSONObject {
        val request = JSONObject().put("jsonrpc", "2.0").put("id", 2).put("method", method).put("params", params)
        return post(server, request, session).first
    }

    private fun post(server: NativeMcpServer, payload: JSONObject, session: String?): Pair<JSONObject, String> {
        val requestBuilder = Request.Builder().url(server.endpoint)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("MCP-Protocol-Version", "2025-03-26")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (!session.isNullOrBlank()) requestBuilder.header("Mcp-Session-Id", session)
        http.newCall(requestBuilder.build()).execute().use { response ->
            if (response.code in 300..399) error("MCP redirects are disabled.")
            if (response.code !in setOf(200, 202)) error("MCP server returned HTTP " + response.code + ".")
            val responseBody = response.body
            require(responseBody == null || responseBody.contentLength() < 0L || responseBody.contentLength() <= MAX_RESPONSE_CHARS) {
                "MCP response exceeded the 512 KB limit."
            }
            val bytes = java.io.ByteArrayOutputStream()
            responseBody?.byteStream()?.use { input ->
                val buffer = ByteArray(8192)
                var total = 0
                while (total <= MAX_RESPONSE_CHARS) {
                    val read = input.read(buffer, 0, minOf(buffer.size, MAX_RESPONSE_CHARS + 1 - total))
                    if (read <= 0) break
                    bytes.write(buffer, 0, read)
                    total += read
                }
                require(total <= MAX_RESPONSE_CHARS) { "MCP response exceeded the 512 KB limit." }
            }
            val body = bytes.toString(Charsets.UTF_8.name())
            val json = if (body.isBlank()) JSONObject() else JSONObject(body)
            if (payload.has("id") && json.has("error")) error(json.optJSONObject("error")?.optString("message") ?: "MCP JSON-RPC error.")
            return json to (response.header("Mcp-Session-Id") ?: session.orEmpty())
        }
    }

    private fun validateEndpoint(raw: String): URI {
        val uri = URI(raw.trim())
        require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank()) { "MCP servers must use public HTTPS URLs." }
        require(uri.userInfo == null && uri.fragment == null && uri.port in listOf(-1, 443)) {
            "MCP URL must not contain credentials, fragments, or nonstandard ports."
        }
        val host = uri.host.lowercase()
        require(host.contains('.') && host !in setOf("localhost", "localhost.localdomain") &&
            !host.matches(Regex("[0-9.]+")) && !host.contains(":")) {
            "MCP endpoint must use a public DNS hostname, not a local or literal IP address."
        }
        val addresses = InetAddress.getAllByName(host)
        require(addresses.isNotEmpty() && addresses.all(::isPublicAddress)) { "MCP hostname resolves to a private or restricted network." }
        return uri
    }

    private fun findServer(name: String): NativeMcpServer =
        readServers().firstOrNull { it.name.equals(name.trim(), true) }
            ?: error("MCP server '" + name + "' is not registered. Register and approve it first.")

    private fun readServers(): List<NativeMcpServer> {
        val array = runCatching { JSONArray(prefs.getString(KEY_SERVERS, "[]") ?: "[]") }.getOrDefault(JSONArray())
        return (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val name = item.optString("name")
            val endpoint = item.optString("endpoint")
            if (name.isBlank() || endpoint.isBlank()) null else NativeMcpServer(name, endpoint)
        }
    }

    private fun encodeServers(items: List<NativeMcpServer>) = JSONArray().apply {
        items.take(MAX_SERVERS).forEach { put(JSONObject().put("name", it.name).put("endpoint", it.endpoint)) }
    }

    private fun contentText(array: JSONArray): String =
        (0 until array.length()).mapNotNull { array.optJSONObject(it)?.optString("text")?.takeIf(String::isNotBlank) }
            .joinToString("\n").take(4000)

    private fun isPublicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress) return false
        if (address is Inet6Address) {
            val first = address.address[0].toInt() and 0xff
            if ((first and 0xfe) == 0xfc) return false
        }
        return true
    }

    companion object {
        private const val KEY_SERVERS = "servers"
        private const val MAX_SERVERS = 12
        private const val MAX_RESPONSE_CHARS = 512 * 1024
    }
}
