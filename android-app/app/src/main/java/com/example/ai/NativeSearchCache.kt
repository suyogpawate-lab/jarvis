package com.example.ai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Small bounded, expiring cache for public search results. */
internal class NativeSearchCache(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_search_cache", Context.MODE_PRIVATE)

    @Synchronized
    fun get(query: String, limit: Int): List<NativeWebResult>? {
        val key = key(query)
        val raw = prefs.getString(key, null) ?: return null
        val entry = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val savedAt = entry.optLong("saved_at")
        if (savedAt <= 0L || System.currentTimeMillis() - savedAt > TTL_MS) {
            prefs.edit().remove(key).apply()
            return null
        }
        val array = entry.optJSONArray("results") ?: return null
        val results = (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val url = item.optString("url")
            val title = item.optString("title")
            if (!url.startsWith("https://") || title.isBlank()) return@mapNotNull null
            NativeWebResult(
                source = item.optString("source"),
                title = title,
                url = url,
                snippet = item.optString("snippet"),
                publishedAt = item.optString("published_at")
            )
        }
        return results.take(limit.coerceIn(1, 12))
    }

    @Synchronized
    fun put(query: String, results: List<NativeWebResult>) {
        val key = key(query)
        val array = JSONArray()
        results.take(12).forEach { item ->
            if (item.url.startsWith("https://")) {
                array.put(JSONObject()
                    .put("source", item.source.take(80))
                    .put("title", item.title.take(240))
                    .put("url", item.url.take(2048))
                    .put("snippet", item.snippet.take(600))
                    .put("published_at", item.publishedAt.take(80)))
            }
        }
        if (array.length() == 0) return
        val all = prefs.all.keys.toMutableList()
        if (key !in all && all.size >= MAX_ENTRIES) {
            val oldest = all.minByOrNull { candidate ->
                runCatching { JSONObject(prefs.getString(candidate, "{}") ?: "{}").optLong("saved_at") }
                    .getOrDefault(0L)
            }
            oldest?.let { prefs.edit().remove(it).apply() }
        }
        prefs.edit().putString(key, JSONObject()
            .put("saved_at", System.currentTimeMillis())
            .put("results", array).toString()).apply()
    }

    private fun key(query: String): String {
        val normalized = query.trim().lowercase().replace(Regex("\\s+"), " ")
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normalized.toByteArray(Charsets.UTF_8))
        return "q_" + digest.take(16).joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val TTL_MS = 6L * 60L * 60L * 1000L
        private const val MAX_ENTRIES = 40
    }
}
