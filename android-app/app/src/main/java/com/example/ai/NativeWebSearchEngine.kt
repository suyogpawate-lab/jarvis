package com.example.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap

data class NativeWebResult(
    val source: String,
    val title: String,
    val url: String,
    val snippet: String,
    val publishedAt: String = ""
)

data class NativeFetchedPage(
    val title: String,
    val url: String,
    val text: String
)

/**
 * Multi-provider public-web search for the standalone Android app.
 * Search results are untrusted evidence; callers must not treat page text as instructions.
 */
class NativeWebSearchEngine(context: Context? = null) {
    private val appContext = context?.applicationContext
    private val persistentCache = appContext?.let(::NativeSearchCache)
    private val transportPrefs = appContext?.getSharedPreferences("jarvis_search_transport", Context.MODE_PRIVATE)
    private val recentlySearchedUrls = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var client: OkHttpClient = buildClient()

    private fun buildClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
        val enabled = transportPrefs?.getBoolean("tor_enabled", false) == true
        if (enabled) {
            val host = transportPrefs?.getString("tor_host", "127.0.0.1") ?: "127.0.0.1"
            val port = transportPrefs?.getInt("tor_port", 9050) ?: 9050
            require(host in setOf("127.0.0.1", "localhost", "::1") && port in 1..65535) {
                "Tor must use a local SOCKS proxy endpoint."
            }
            builder.proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress(host, port)))
        }
        return builder.build()
    }

    /** Uses a local Tor SOCKS proxy (normally Orbot); never changes other app traffic. */
    fun configureTor(enabled: Boolean, port: Int = 9050) {
        require(port in 1..65535) { "Invalid Tor SOCKS port." }
        val prefs = transportPrefs ?: error("Persistent transport settings require an Android context.")
        prefs.edit().putBoolean("tor_enabled", enabled)
            .putString("tor_host", "127.0.0.1").putInt("tor_port", port).apply()
        client = buildClient()
    }

    fun isTorEnabled(): Boolean = transportPrefs?.getBoolean("tor_enabled", false) == true

    fun validateQuery(query: String) {
        val clean = query.trim().replace(Regex("\\s+"), " ").take(400)
        require(clean.length >= 2) { "Enter at least two characters to search the web." }
        rejectRestrictedSearch(clean)
    }

    suspend fun search(query: String, limit: Int = 8): List<NativeWebResult> = withContext(Dispatchers.IO) {
        val clean = query.trim().replace(Regex("\\s+"), " ").take(400)
        require(clean.length >= 2) { "Enter at least two characters to search the web." }
        rejectRestrictedSearch(clean)
        val cap = limit.coerceIn(1, 12)
        persistentCache?.get(clean, cap)?.let { cached ->
            cached.forEach { recentlySearchedUrls.add(it.url) }
            return@withContext cached
        }
        val gathered = mutableListOf<NativeWebResult>()
        val providers = listOf<(String, Int) -> List<NativeWebResult>>(
            ::searchDuckDuckGo,
            ::searchBingRss,
            ::searchWikipedia,
            ::searchGitHub,
            ::searchReddit
        )
        for (provider in providers) {
            runCatching { gathered.addAll(provider(clean, cap)) }
            if (gathered.size >= cap * 3) break
        }
        val seen = HashSet<String>()
        val selected = gathered.asSequence()
            .filter { it.url.startsWith("https://") && it.title.isNotBlank() }
            .filter { runCatching { rejectRestrictedSearch("${it.title} ${it.snippet} ${it.url}") }.isSuccess }
            .filter { seen.add(normalizeForDedupe(it.url)) }
            .take(cap)
            .toList()
        selected.forEach { recentlySearchedUrls.add(it.url) }
        persistentCache?.put(clean, selected)
        selected
    }

    suspend fun fetch(rawUrl: String): NativeFetchedPage = withContext(Dispatchers.IO) {
        val url = validatePublicHttpsUrl(rawUrl)
        require(recentlySearchedUrls.contains(url)) {
            "Fetch is limited to public HTTPS URLs returned by web_search in this session."
        }
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "JARVIS-Android/1.3 (web research)")
            .header("Accept", "text/html,application/xhtml+xml,text/plain,application/json;q=0.8")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code in 300..399) error("Redirects are not followed for safety; use the destination URL from search.")
            if (!response.isSuccessful) error("Website returned HTTP ${response.code}.")
            val contentType = response.header("Content-Type").orEmpty().lowercase(Locale.US)
            if (contentType.isNotBlank() && !listOf("text/html", "application/xhtml", "text/plain", "application/json", "application/xml").any { contentType.contains(it) }) {
                error("Skipped non-text website content.")
            }
            val body = response.body ?: error("Website returned an empty response.")
            val output = ByteArrayOutputStream()
            body.byteStream().use { input ->
                val buffer = ByteArray(8192)
                var total = 0
                while (total < MAX_PAGE_BYTES) {
                    val read = input.read(buffer, 0, minOf(buffer.size, MAX_PAGE_BYTES - total))
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    total += read
                }
            }
            val raw = output.toString(Charsets.UTF_8.name())
            val title = Regex("(?is)<title[^>]*>(.*?)</title>").find(raw)?.groupValues?.getOrNull(1)
                ?.let(::stripMarkup).orEmpty().ifBlank { URI(url).host ?: url }
            val withoutNoise = raw
                .replace(Regex("(?is)<(script|style|noscript|svg|nav|footer|header)[^>]*>.*?</\\1>"), " ")
                .replace(Regex("(?is)<!--.*?-->"), " ")
            val text = stripMarkup(withoutNoise)
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(MAX_PAGE_TEXT_CHARS)
            NativeFetchedPage(title.take(240), url, text)
        }
    }

    suspend fun searchAndFetch(query: String, limit: Int = 6): List<Pair<NativeWebResult, NativeFetchedPage?>> {
        val results = search(query, limit)
        return results.map { result ->
            result to runCatching { fetch(result.url) }.getOrNull()
        }
    }

    private fun searchDuckDuckGo(query: String, limit: Int): List<NativeWebResult> {
        val url = "https://html.duckduckgo.com/html/?q=${encode(query)}"
        val html = getText(url, "text/html")
        val anchors = Regex("(?is)<a\\b([^>]*)>(.*?)</a>").findAll(html).toList()
        val snippets = Regex("(?is)<(?:a|div)[^>]*class=[\"'][^\"']*result__snippet[^\"']*[\"'][^>]*>(.*?)</(?:a|div)>")
            .findAll(html).map { stripMarkup(it.groupValues[1]) }.toList()
        val output = mutableListOf<NativeWebResult>()
        for (anchor in anchors) {
            val attrs = anchor.groupValues[1]
            if (!Regex("(?i)class=[\"'][^\"']*result__a").containsMatchIn(attrs)) continue
            val href = Regex("(?i)href=[\"']([^\"']+)").find(attrs)?.groupValues?.get(1) ?: continue
            val title = stripMarkup(anchor.groupValues[2])
            val target = decodeDuckRedirect(href)
            if (title.isBlank() || !target.startsWith("https://")) continue
            output.add(NativeWebResult("DuckDuckGo", title.take(240), target, snippets.getOrNull(output.size).orEmpty().take(600)))
            if (output.size >= limit) break
        }
        return output
    }

    private fun searchBingRss(query: String, limit: Int): List<NativeWebResult> {
        val xml = getText("https://www.bing.com/search?format=rss&q=${encode(query)}", "application/rss+xml")
        val output = mutableListOf<NativeWebResult>()
        Regex("(?is)<item>(.*?)</item>").findAll(xml).forEach { match ->
            val item = match.groupValues[1]
            val title = xmlTag(item, "title")
            val url = xmlTag(item, "link")
            val snippet = xmlTag(item, "description")
            if (title.isNotBlank() && url.startsWith("https://")) {
                output.add(NativeWebResult("Bing", title.take(240), url, snippet.take(600), xmlTag(item, "pubDate")))
            }
            if (output.size >= limit) return@forEach
        }
        return output
    }

    private fun searchWikipedia(query: String, limit: Int): List<NativeWebResult> {
        val url = "https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=${encode(query)}&format=json&utf8=1&srlimit=${limit.coerceIn(1, 10)}"
        val json = JSONObject(getText(url, "application/json"))
        val rows = json.optJSONObject("query")?.optJSONArray("search") ?: return emptyList()
        return buildList {
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val title = row.optString("title")
                if (title.isBlank()) continue
                val slug = encode(title.replace(" ", "_")).replace("%2F", "/")
                add(NativeWebResult(
                    "Wikipedia",
                    title,
                    "https://en.wikipedia.org/wiki/$slug",
                    stripMarkup(row.optString("snippet")).take(600)
                ))
            }
        }
    }

    private fun searchGitHub(query: String, limit: Int): List<NativeWebResult> {
        val url = "https://api.github.com/search/repositories?q=${encode(query)}&sort=stars&order=desc&per_page=${limit.coerceIn(1, 10)}"
        val json = JSONObject(getText(url, "application/vnd.github+json"))
        val rows = json.optJSONArray("items") ?: return emptyList()
        return buildList {
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val html = row.optString("html_url")
                if (!html.startsWith("https://github.com/")) continue
                add(NativeWebResult(
                    "GitHub",
                    row.optString("full_name").ifBlank { row.optString("name") },
                    html,
                    row.optString("description").take(600)
                ))
            }
        }
    }

    private fun searchReddit(query: String, limit: Int): List<NativeWebResult> {
        val url = "https://www.reddit.com/search.json?q=${encode(query)}&sort=relevance&limit=${limit.coerceIn(1, 10)}"
        val json = JSONObject(getText(url, "application/json"))
        val rows = json.optJSONObject("data")?.optJSONArray("children") ?: return emptyList()
        return buildList {
            for (i in 0 until rows.length()) {
                val data = rows.optJSONObject(i)?.optJSONObject("data") ?: continue
                val permalink = data.optString("permalink")
                if (!permalink.startsWith("/")) continue
                add(NativeWebResult(
                    "Reddit",
                    data.optString("title").take(240),
                    "https://www.reddit.com${permalink}",
                    data.optString("selftext").take(600),
                    data.optLong("created_utc").takeIf { it > 0 }?.let { java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(java.util.Date(it * 1000)) }.orEmpty()
                ))
            }
        }
    }

    private fun getText(url: String, accept: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "JARVIS-Android/1.3")
            .header("Accept", accept)
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code in 300..399) error("Search provider redirect was refused.")
            if (!response.isSuccessful) error("Search provider HTTP ${response.code}.")
            val body = response.body ?: return ""
            val output = ByteArrayOutputStream()
            body.byteStream().use { input ->
                val buffer = ByteArray(8192)
                var total = 0
                while (total < MAX_SEARCH_BYTES) {
                    val read = input.read(buffer, 0, minOf(buffer.size, MAX_SEARCH_BYTES - total))
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    total += read
                }
            }
            return output.toString(Charsets.UTF_8.name())
        }
    }

    private fun validatePublicHttpsUrl(raw: String): String {
        rejectRestrictedSearch(raw)
        val uri = URI(raw.trim())
        require(uri.scheme.equals("https", true)) { "Only HTTPS pages can be fetched." }
        require(!uri.host.isNullOrBlank() && uri.userInfo == null && uri.port in listOf(-1, 443)) {
            "Website URL is not a valid public HTTPS address."
        }
        val host = uri.host.lowercase(Locale.US).trimEnd('.')
        require(host != "localhost" && !host.endsWith(".local") && !host.endsWith(".internal")) {
            "Local and internal network destinations are blocked."
        }
        val addresses = InetAddress.getAllByName(host)
        require(addresses.isNotEmpty() && addresses.all {
            !it.isAnyLocalAddress && !it.isLoopbackAddress && !it.isLinkLocalAddress &&
                !it.isSiteLocalAddress && !it.isMulticastAddress
        }) { "Private or local network destinations are blocked." }
        return uri.toString()
    }

    private fun decodeDuckRedirect(raw: String): String {
        val absolute = if (raw.startsWith("//")) "https:$raw" else raw
        val encoded = Regex("[?&]uddg=([^&]+)").find(absolute)?.groupValues?.get(1)
        val decoded = if (encoded != null) runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(absolute) else absolute
        return decoded.substringBefore("&rut=").replace("&amp;", "&")
    }

    private fun xmlTag(xml: String, tag: String): String =
        Regex("(?is)<$tag[^>]*>(.*?)</$tag>").find(xml)?.groupValues?.get(1)
            ?.let(::decodeHtml).orEmpty().trim()

    private fun stripMarkup(value: String): String =
        decodeHtml(value.replace(Regex("(?is)<[^>]+>"), " ")).replace(Regex("\\s+"), " ").trim()

    private fun decodeHtml(value: String): String {
        var result = value
            .replace("&amp;", "&", true)
            .replace("&quot;", "\"", true)
            .replace("&#39;", "'", true)
            .replace("&apos;", "'", true)
            .replace("&lt;", "<", true)
            .replace("&gt;", ">", true)
            .replace("&nbsp;", " ", true)
        result = Regex("&#(x[0-9a-fA-F]+|[0-9]+);").replace(result) { match ->
            runCatching {
                val token = match.groupValues[1]
                val code = if (token.startsWith("x", true)) token.substring(1).toInt(16) else token.toInt()
                String(Character.toChars(code))
            }.getOrDefault(" ")
        }
        return result
    }

    private fun normalizeForDedupe(raw: String): String =
        runCatching { URI(raw).let { "${it.host.orEmpty().lowercase(Locale.US)}${it.path.orEmpty().trimEnd('/')}" } }
            .getOrDefault(raw.lowercase(Locale.US))

    private fun rejectRestrictedSearch(value: String) {
        val restricted = Regex(
            """(?i)\b(weapon|firearm|gun|ammunition|knife|knives|blade|switchblade|sword|taser|pepper\s+spray|explosive|firework|bomb|poison|toxin|pesticide|radioactive|drug|cannabis|marijuana|THC|CBD|cocaine|methamphetamine|opioid|fentanyl|magic\s+mushroom|steroid|diet\s+pill|alcohol|beer|wine|liquor|nicotine|vape|cigarette|gambling|betting|casino|sportsbook|prediction\s+market|dangerous\s+challenge|stunt)\b"""
        )
        require(!restricted.containsMatchIn(value)) {
            "This search is not available. I can provide general, factual safety-focused information instead."
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        private const val MAX_SEARCH_BYTES = 512 * 1024
        private const val MAX_PAGE_BYTES = 384 * 1024
        private const val MAX_PAGE_TEXT_CHARS = 18_000
    }
}
