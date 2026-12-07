package com.example.integrations

import android.util.Base64
import com.example.data.ProviderSecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Exact 6 official host-pinned App Connectors from `suyogpawate-lab/jarvis`
 * (`integrations/providers.py` + `integrations/connectors.py`), running natively on Android
 * WITHOUT Termux or Python.
 */
enum class AppConnectorId(
    val key: String,
    val displayName: String,
    val apiBase: String,
    val allowedHosts: Set<String>,
    val tokenHelp: String,
    val capabilities: String
) {
    GMAIL(
        key = "google",
        displayName = "Gmail (Google)",
        apiBase = "https://gmail.googleapis.com/gmail/v1/",
        allowedHosts = setOf("imap.gmail.com", "smtp.gmail.com", "gmail.googleapis.com", "www.googleapis.com"),
        tokenHelp = "Enter your Gmail address + 16-char Google App Password (myaccount.google.com → Security → App passwords) or OAuth2 token",
        capabilities = "Automatically read & search inbox emails via TLS IMAP, and send emails directly via TLS SMTP"
    ),
    GITHUB(
        key = "github",
        displayName = "GitHub",
        apiBase = "https://api.github.com/",
        allowedHosts = setOf("api.github.com"),
        tokenHelp = "GitHub Personal Access Token or OAuth token (read:user, notifications, repo)",
        capabilities = "Check notifications, list updated repositories, star repos"
    ),
    REDDIT(
        key = "reddit",
        displayName = "Reddit",
        apiBase = "https://oauth.reddit.com/",
        allowedHosts = setOf("oauth.reddit.com"),
        tokenHelp = "Reddit OAuth2 Bearer token (identity, read)",
        capabilities = "Browse hot, new, top, and rising Reddit front-page feeds"
    ),
    YOUTUBE(
        key = "youtube",
        displayName = "YouTube",
        apiBase = "https://youtube.googleapis.com/youtube/v3/",
        allowedHosts = setOf("youtube.googleapis.com", "www.googleapis.com"),
        tokenHelp = "Google OAuth2 access token with youtube.readonly scope",
        capabilities = "List your YouTube channel subscriptions"
    ),
    META(
        key = "meta",
        displayName = "Meta Pages",
        apiBase = "https://graph.facebook.com/v26.0/",
        allowedHosts = setOf("graph.facebook.com"),
        tokenHelp = "Meta Graph API User/Page access token (pages_show_list)",
        capabilities = "List managed Meta / Facebook Pages and permissions"
    ),
    LINKEDIN(
        key = "linkedin",
        displayName = "LinkedIn",
        apiBase = "https://api.linkedin.com/v2/",
        allowedHosts = setOf("api.linkedin.com"),
        tokenHelp = "LinkedIn OAuth2 access token (openid, profile, email)",
        capabilities = "Fetch your LinkedIn profile identity"
    );

    companion object {
        fun fromKey(key: String): AppConnectorId? =
            entries.firstOrNull { it.key.equals(key.trim(), ignoreCase = true) }
    }
}

data class ConnectorActionResult(
    val connector: AppConnectorId,
    val summary: String
)

/**
 * Host-pinned HTTPS REST client matching `ProviderAPI` + typed connectors in `integrations/connectors.py`.
 * - Enforces HTTPS + exact `allowedHosts` pinning
 * - Disables HTTP redirects (`followRedirects(false)`) so Bearer tokens never leak
 * - Reads user tokens exclusively from hardware-encrypted [ProviderSecretStore]
 */
class AppConnectorsEngine(
    private val secretStore: ProviderSecretStore
) {
    private val gmailImapSmtp = GmailImapSmtpClient()

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun isConnected(connector: AppConnectorId): Boolean {
        val secret = secretStore.getConnectorToken(connector.key)
        if (secret.isBlank()) return false
        return if (connector == AppConnectorId.GMAIL) {
            secret.startsWith("ya29.") || secretStore.getGmailAddress().contains("@")
        } else {
            true
        }
    }

    suspend fun testConnector(connector: AppConnectorId): Result<ConnectorActionResult> =
        when (connector) {
            AppConnectorId.GMAIL -> gmailListMessages(query = "", limit = 5)
            AppConnectorId.GITHUB -> githubRepositories(limit = 5)
            AppConnectorId.REDDIT -> redditFrontPage(sort = "hot", limit = 5)
            AppConnectorId.YOUTUBE -> youtubeSubscriptions(limit = 5)
            AppConnectorId.META -> metaPages()
            AppConnectorId.LINKEDIN -> linkedinProfile()
        }

    /**
     * Natural-language voice & chat router for official App Connectors.
     * Returns null if the prompt is not a connector command.
     */
    suspend fun tryExecuteNaturalCommand(rawInput: String): Result<ConnectorActionResult>? {
        val text = rawInput.trim()
        val lower = text.lowercase(Locale.US)

        // Gmail direct automatic send:
        // e.g. "send email to alice@example.com subject Hello body I am on my way"
        // or   "email bob@gmail.com about meeting: running 10 mins late"
        val sendEmailFull = Regex(
            """(?:send\s+)?(?:an?\s+)?(?:gmail|email)\s+to\s+([^\s,;]+@[^\s,;]+)\s+(?:subject|about)\s+(.+?)\s+(?:body|saying|message|:)\s+(.+)""",
            RegexOption.IGNORE_CASE
        ).find(text)
        if (sendEmailFull != null) {
            val to = sendEmailFull.groupValues[1].trim()
            val subject = sendEmailFull.groupValues[2].trim().trimEnd(':')
            val body = sendEmailFull.groupValues[3].trim()
            return gmailSendMessage(to = to, subject = subject, bodyText = body)
        }
        val sendEmailSimple = Regex(
            """(?:send\s+)?(?:an?\s+)?(?:gmail|email)\s+to\s+([^\s,;]+@[^\s,;]+)\s+(?:saying|that|:)\s+(.+)""",
            RegexOption.IGNORE_CASE
        ).find(text)
        if (sendEmailSimple != null) {
            val to = sendEmailSimple.groupValues[1].trim()
            val body = sendEmailSimple.groupValues[2].trim()
            return gmailSendMessage(to = to, subject = "Message from JARVIS", bodyText = body)
        }

        // Gmail read / search inbox
        if (lower.contains("gmail") || lower.contains("check email") || lower.contains("check my email") ||
            lower.contains("my emails") || lower.contains("unread email") || lower.contains("inbox")
        ) {
            val searchQuery = when {
                lower.contains("unread") -> "unread"
                else -> Regex("""(?:search|find)\s+(?:my\s+)?(?:gmail|emails?|inbox)\s+(?:for\s+)?(.+)""")
                    .find(lower)?.groupValues?.get(1)?.trim().orEmpty()
            }
            return gmailListMessages(query = searchQuery, limit = 6)
        }

        // GitHub notifications / repos
        if (lower.contains("github notification")) {
            return githubNotifications(limit = 8)
        }
        if (lower.contains("github repo") || lower.contains("my repos") || lower.contains("my repositories")) {
            return githubRepositories(limit = 8)
        }
        val starMatch = Regex("""star\s+(?:github\s+)?(?:repo\s+)?([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)""").find(text)
        if (starMatch != null) {
            val parts = starMatch.groupValues[1].split("/")
            if (parts.size == 2) {
                return githubStarRepository(parts[0], parts[1])
            }
        }

        // Reddit feed
        if (lower.contains("reddit feed") || lower.contains("reddit front") || lower.contains("check reddit")) {
            val sort = when {
                lower.contains("new") -> "new"
                lower.contains("top") -> "top"
                lower.contains("rising") -> "rising"
                else -> "hot"
            }
            return redditFrontPage(sort = sort, limit = 6)
        }

        // YouTube subscriptions
        if (lower.contains("youtube subscription") || lower.contains("my youtube channels")) {
            return youtubeSubscriptions(limit = 8)
        }

        // Meta Pages
        if (lower.contains("meta pages") || lower.contains("facebook pages")) {
            return metaPages()
        }

        // LinkedIn Profile
        if (lower.contains("linkedin profile") || lower.contains("my linkedin")) {
            return linkedinProfile()
        }

        return null
    }

    // -------------------------------------------------------------------------
    // 1. Gmail Connector (Direct TLS IMAP/SMTP with Gmail + App Password, or OAuth2 REST)
    // -------------------------------------------------------------------------

    private fun shouldUseGmailAppPassword(): Boolean {
        val secret = secretStore.getConnectorToken(AppConnectorId.GMAIL.key)
        val email = secretStore.getGmailAddress()
        return email.contains("@") && secret.isNotBlank() && !secret.startsWith("ya29.")
    }

    suspend fun gmailListMessages(query: String = "", limit: Int = 8): Result<ConnectorActionResult> =
        withContext(Dispatchers.IO) {
            if (shouldUseGmailAppPassword()) {
                val email = secretStore.getGmailAddress()
                val appPass = secretStore.getConnectorToken(AppConnectorId.GMAIL.key)
                return@withContext gmailImapSmtp.listMessages(email, appPass, query, limit.coerceAtMost(8))
                    .map { items ->
                        if (items.isEmpty()) {
                            ConnectorActionResult(
                                AppConnectorId.GMAIL,
                                if (query.isBlank()) "Connected to $email (IMAP). No recent emails found."
                                else "Connected to $email (IMAP). No emails matched \"$query\"."
                            )
                        } else {
                            val lines = items.mapIndexed { idx, msg ->
                                val snip = if (msg.snippet.isNotBlank()) " — ${msg.snippet}" else ""
                                "${idx + 1}. ${msg.subject} (${msg.from})$snip"
                            }
                            val header = if (query.isBlank()) {
                                "Latest Gmail messages ($email):"
                            } else {
                                "Gmail results for \"$query\" ($email):"
                            }
                            ConnectorActionResult(AppConnectorId.GMAIL, "$header\n${lines.joinToString("\n")}")
                        }
                    }
            }

            runCatching {
                val email = secretStore.getGmailAddress()
                val secret = secretStore.getConnectorToken(AppConnectorId.GMAIL.key)
                if (secret.isNotBlank() && !secret.startsWith("ya29.") && !email.contains("@")) {
                    error("Gmail address is missing! Enter your Gmail address (you@gmail.com) along with your 16-char Google App Password in Automate → Connectors → Gmail.")
                }

                val params = linkedMapOf("maxResults" to limit.coerceIn(1, 25).toString())
                if (query.isNotBlank()) params["q"] = query
                val body = executePinnedRequest(AppConnectorId.GMAIL, "GET", "users/me/messages", params)
                val obj = JSONObject(body)
                val msgs = obj.optJSONArray("messages") ?: JSONArray()
                if (msgs.length() == 0) {
                    return@runCatching ConnectorActionResult(
                        AppConnectorId.GMAIL,
                        if (query.isBlank()) "Your Gmail inbox has no recent messages." else "No Gmail messages matched \"$query\"."
                    )
                }

                val lines = mutableListOf<String>()
                val fetchCount = msgs.length().coerceAtMost(5)
                for (i in 0 until fetchCount) {
                    val id = msgs.optJSONObject(i)?.optString("id").orEmpty()
                    if (id.isBlank()) continue
                    val metaRaw = runCatching {
                        executePinnedRequest(
                            AppConnectorId.GMAIL,
                            "GET",
                            "users/me/messages/${urlEncode(id)}",
                            mapOf("format" to "metadata", "metadataHeaders" to "Subject")
                        )
                    }.getOrNull()
                    if (metaRaw != null) {
                        val m = JSONObject(metaRaw)
                        val snippet = m.optString("snippet").trim().take(90)
                        val headers = m.optJSONObject("payload")?.optJSONArray("headers") ?: JSONArray()
                        var subject = "(No subject)"
                        for (h in 0 until headers.length()) {
                            val ho = headers.optJSONObject(h)
                            if (ho?.optString("name").equals("Subject", ignoreCase = true)) {
                                subject = ho?.optString("value").orEmpty().ifBlank { "(No subject)" }
                            }
                        }
                        lines.add("${i + 1}. $subject — $snippet")
                    }
                }
                val header = if (query.isBlank()) "Latest Gmail messages:" else "Gmail results for \"$query\":"
                ConnectorActionResult(AppConnectorId.GMAIL, "$header\n${lines.joinToString("\n")}")
            }
        }

    suspend fun gmailSendMessage(to: String, subject: String, bodyText: String): Result<ConnectorActionResult> =
        withContext(Dispatchers.IO) {
            if (shouldUseGmailAppPassword()) {
                val email = secretStore.getGmailAddress()
                val appPass = secretStore.getConnectorToken(AppConnectorId.GMAIL.key)
                return@withContext gmailImapSmtp.sendEmail(email, appPass, to, subject, bodyText)
                    .map {
                        ConnectorActionResult(
                            AppConnectorId.GMAIL,
                            "Sent email automatically from $email to $to (subject: \"$subject\")."
                        )
                    }
            }

            runCatching {
                require(to.contains("@")) { "Valid recipient email is required." }
                val rfc2822 = "To: ${to.trim()}\r\nSubject: ${subject.trim()}\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\n$bodyText"
                val rawEncoded = Base64.encodeToString(
                    rfc2822.toByteArray(Charsets.UTF_8),
                    Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
                )
                val payload = JSONObject().put("raw", rawEncoded).toString()
                executePinnedRequest(AppConnectorId.GMAIL, "POST", "users/me/messages/send", jsonBody = payload)
                ConnectorActionResult(AppConnectorId.GMAIL, "Sent Gmail message to $to with subject \"$subject\".")
            }
        }

    // -------------------------------------------------------------------------
    // 2. GitHub Connector (mirrors GitHubConnector)
    // -------------------------------------------------------------------------

    suspend fun githubNotifications(limit: Int = 8): Result<ConnectorActionResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val raw = executePinnedRequest(
                    AppConnectorId.GITHUB,
                    "GET",
                    "notifications",
                    mapOf("all" to "false", "per_page" to limit.coerceIn(1, 30).toString())
                )
                val arr = JSONArray(raw)
                if (arr.length() == 0) {
                    return@runCatching ConnectorActionResult(AppConnectorId.GITHUB, "No unread GitHub notifications.")
                }
                val lines = (0 until arr.length().coerceAtMost(8)).map { i ->
                    val item = arr.getJSONObject(i)
                    val repo = item.optJSONObject("repository")?.optString("full_name").orEmpty()
                    val title = item.optJSONObject("subject")?.optString("title").orEmpty()
                    val reason = item.optString("reason")
                    "${i + 1}. [$repo] $title ($reason)"
                }
                ConnectorActionResult(AppConnectorId.GITHUB, "GitHub notifications:\n${lines.joinToString("\n")}")
            }
        }

    suspend fun githubRepositories(limit: Int = 8): Result<ConnectorActionResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val raw = executePinnedRequest(
                    AppConnectorId.GITHUB,
                    "GET",
                    "user/repos",
                    mapOf("sort" to "updated", "per_page" to limit.coerceIn(1, 30).toString())
                )
                val arr = JSONArray(raw)
                if (arr.length() == 0) {
                    return@runCatching ConnectorActionResult(AppConnectorId.GITHUB, "No GitHub repositories found.")
                }
                val lines = (0 until arr.length().coerceAtMost(8)).map { i ->
                    val repo = arr.getJSONObject(i)
                    val name = repo.optString("full_name")
                    val stars = repo.optInt("stargazers_count", 0)
                    val vis = if (repo.optBoolean("private", false)) "private" else "public"
                    "${i + 1}. $name ($vis · ★$stars)"
                }
                ConnectorActionResult(AppConnectorId.GITHUB, "Recently updated GitHub repositories:\n${lines.joinToString("\n")}")
            }
        }

    suspend fun githubStarRepository(owner: String, repository: String): Result<ConnectorActionResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val path = "user/starred/${urlEncode(owner)}/${urlEncode(repository)}"
                executePinnedRequest(AppConnectorId.GITHUB, "PUT", path, jsonBody = "")
                ConnectorActionResult(AppConnectorId.GITHUB, "Starred GitHub repository $owner/$repository.")
            }
        }

    // -------------------------------------------------------------------------
    // 3. Reddit Connector (mirrors RedditConnector)
    // -------------------------------------------------------------------------

    suspend fun redditFrontPage(sort: String = "hot", limit: Int = 6): Result<ConnectorActionResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val safeSort = if (sort in setOf("hot", "new", "top", "rising")) sort else "hot"
                val raw = executePinnedRequest(
                    AppConnectorId.REDDIT,
                    "GET",
                    "$safeSort.json",
                    mapOf("limit" to limit.coerceIn(1, 25).toString(), "raw_json" to "1")
                )
                val children = JSONObject(raw).optJSONObject("data")?.optJSONArray("children") ?: JSONArray()
                if (children.length() == 0) {
                    return@runCatching ConnectorActionResult(AppConnectorId.REDDIT, "Reddit $safeSort feed returned no posts.")
                }
                val lines = (0 until children.length().coerceAtMost(6)).map { i ->
                    val data = children.getJSONObject(i).optJSONObject("data") ?: JSONObject()
                    val sub = data.optString("subreddit_name_prefixed")
                    val title = data.optString("title").take(95)
                    val ups = data.optInt("ups", 0)
                    "${i + 1}. [$sub · ↑$ups] $title"
                }
                ConnectorActionResult(AppConnectorId.REDDIT, "Reddit ($safeSort):\n${lines.joinToString("\n")}")
            }
        }

    // -------------------------------------------------------------------------
    // 4. YouTube Connector (mirrors YouTubeConnector)
    // -------------------------------------------------------------------------

    suspend fun youtubeSubscriptions(limit: Int = 8): Result<ConnectorActionResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val raw = executePinnedRequest(
                    AppConnectorId.YOUTUBE,
                    "GET",
                    "subscriptions",
                    mapOf(
                        "part" to "snippet",
                        "mine" to "true",
                        "maxResults" to limit.coerceIn(1, 25).toString()
                    )
                )
                val items = JSONObject(raw).optJSONArray("items") ?: JSONArray()
                if (items.length() == 0) {
                    return@runCatching ConnectorActionResult(AppConnectorId.YOUTUBE, "No YouTube subscriptions found.")
                }
                val lines = (0 until items.length().coerceAtMost(8)).map { i ->
                    val title = items.getJSONObject(i).optJSONObject("snippet")?.optString("title").orEmpty()
                    "${i + 1}. $title"
                }
                ConnectorActionResult(AppConnectorId.YOUTUBE, "YouTube subscriptions:\n${lines.joinToString("\n")}")
            }
        }

    // -------------------------------------------------------------------------
    // 5. Meta Pages Connector (mirrors MetaPagesConnector)
    // -------------------------------------------------------------------------

    suspend fun metaPages(): Result<ConnectorActionResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val raw = executePinnedRequest(
                    AppConnectorId.META,
                    "GET",
                    "me/accounts",
                    mapOf("fields" to "id,name,tasks")
                )
                val data = JSONObject(raw).optJSONArray("data") ?: JSONArray()
                if (data.length() == 0) {
                    return@runCatching ConnectorActionResult(AppConnectorId.META, "No managed Meta Pages found for this token.")
                }
                val lines = (0 until data.length().coerceAtMost(10)).map { i ->
                    val p = data.getJSONObject(i)
                    "${i + 1}. ${p.optString("name")} (id: ${p.optString("id")})"
                }
                ConnectorActionResult(AppConnectorId.META, "Meta Pages:\n${lines.joinToString("\n")}")
            }
        }

    // -------------------------------------------------------------------------
    // 6. LinkedIn Profile Connector (mirrors LinkedInProfileConnector)
    // -------------------------------------------------------------------------

    suspend fun linkedinProfile(): Result<ConnectorActionResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val raw = executePinnedRequest(AppConnectorId.LINKEDIN, "GET", "userinfo")
                val obj = JSONObject(raw)
                val name = obj.optString("name").ifBlank {
                    listOf(obj.optString("given_name"), obj.optString("family_name")).filter { it.isNotBlank() }.joinToString(" ")
                }.ifBlank { "LinkedIn user" }
                val email = obj.optString("email")
                val detail = if (email.isNotBlank()) "$name ($email)" else name
                ConnectorActionResult(AppConnectorId.LINKEDIN, "LinkedIn profile connected: $detail.")
            }
        }

    // -------------------------------------------------------------------------
    // Host-Pinned HTTPS Request Engine (exact mirror of ProviderAPI)
    // -------------------------------------------------------------------------

    private fun executePinnedRequest(
        connector: AppConnectorId,
        method: String,
        path: String,
        params: Map<String, String> = emptyMap(),
        jsonBody: String? = null
    ): String {
        val token = secretStore.getConnectorToken(connector.key)
        require(token.isNotBlank()) {
            "${connector.displayName} is not connected yet. Open the Automate → Connectors tab to add your access token."
        }

        val cleanPath = path.trimStart('/')
        val baseParsed = (connector.apiBase + cleanPath).toHttpUrlOrNull()
            ?: error("Invalid connector API URL.")

        // Enforce strict HTTPS + approved host pinning
        require(baseParsed.scheme == "https" && baseParsed.host in connector.allowedHosts) {
            "Connector API URL is outside the approved host boundary."
        }

        val urlBuilder = baseParsed.newBuilder()
        params.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
        val finalUrl = urlBuilder.build()

        val reqBuilder = Request.Builder()
            .url(finalUrl)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .header("User-Agent", "JARVIS-Android/1.0")

        if (connector == AppConnectorId.GITHUB) {
            reqBuilder.header("X-GitHub-Api-Version", "2022-11-28")
        }

        when (method.uppercase(Locale.US)) {
            "GET" -> reqBuilder.get()
            "DELETE" -> reqBuilder.delete()
            "POST" -> reqBuilder.post((jsonBody ?: "{}").toRequestBody("application/json; charset=utf-8".toMediaType()))
            "PUT" -> reqBuilder.put((jsonBody ?: "").toRequestBody("application/json; charset=utf-8".toMediaType()))
            "PATCH" -> reqBuilder.patch((jsonBody ?: "{}").toRequestBody("application/json; charset=utf-8".toMediaType()))
            else -> error("Unsupported HTTP method: $method")
        }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (resp.code in setOf(301, 302, 303, 307, 308)) {
                error("${connector.displayName} API redirects are blocked to protect your token.")
            }
            if (resp.code == 401 || resp.code == 403) {
                error("${connector.displayName} authorization failed (HTTP ${resp.code}). Please refresh your token in Automate → Connectors.")
            }
            if (!resp.isSuccessful) {
                error("${connector.displayName} API returned HTTP ${resp.code}.")
            }
            return resp.body?.string().orEmpty()
        }
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")
}
