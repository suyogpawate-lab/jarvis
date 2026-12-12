package com.example.data
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.util.Locale

/** Local-only graph for identities and context the device owner explicitly chooses to link. */
class NativeIdentityContextGraph(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_identity_context_graph", Context.MODE_PRIVATE)

    @Synchronized
    fun saveOwnAccountContext(provider: String, accountLabel: String, subject: String, contextText: String): Result<String> = runCatching {
        val service = provider.trim().lowercase(Locale.US)
        require(service in ALLOWED_PROVIDERS) { "Supported providers: github, gmail, reddit, youtube, meta, linkedin, other." }
        val label = accountLabel.trim()
        val topic = subject.trim()
        val detail = contextText.trim()
        require(label.length in 2..120) { "Account label must be 2–120 characters." }
        require(topic.length in 2..120) { "Context subject must be 2–120 characters." }
        require(detail.length in 3..1200) { "Context must be 3–1,200 characters." }
        val key = stableKey(service, label)
        val identities = readArray(KEY_IDENTITIES)
        val existing = (0 until identities.length()).mapNotNull { identities.optJSONObject(it) }.firstOrNull { it.optString("key") == key }
        if (existing == null) identities.put(JSONObject().put("key", key).put("provider", service).put("label", label).put("created_at", System.currentTimeMillis()))
        val contexts = readArray(KEY_CONTEXTS)
        contexts.put(JSONObject().put("id", "ctx_" + System.currentTimeMillis().toString(36))
            .put("identity_key", key).put("subject", topic).put("text", detail).put("updated_at", System.currentTimeMillis()))
        trimArray(identities, MAX_IDENTITIES)
        trimArray(contexts, MAX_CONTEXTS)
        prefs.edit().putString(KEY_IDENTITIES, encrypt(identities.toString())).putString(KEY_CONTEXTS, encrypt(contexts.toString())).apply()
        "Saved local context for $service account '$label' under '$topic'. No credentials or access tokens were stored."
    }

    @Synchronized
    fun search(query: String, limit: Int = 8): List<String> {
        val terms = query.trim().lowercase(Locale.US).split(Regex("\\s+")).filter { it.length >= 2 }.distinct()
        if (terms.isEmpty()) return emptyList()
        val identities = readArray(KEY_IDENTITIES)
        val labels = (0 until identities.length()).mapNotNull { i ->
            identities.optJSONObject(i)?.let { it.optString("key") to "${it.optString("provider")}: ${it.optString("label")}" }
        }.toMap()
        val contexts = readArray(KEY_CONTEXTS)
        return (0 until contexts.length()).mapNotNull { i ->
            val item = contexts.optJSONObject(i) ?: return@mapNotNull null
            val label = labels[item.optString("identity_key")] ?: return@mapNotNull null
            val subject = item.optString("subject")
            val detail = item.optString("text")
            val haystack = "$label $subject $detail".lowercase(Locale.US)
            val score = terms.count { term -> haystack.contains(term) }
            if (score == 0) null else score to "[$label] $subject: $detail"
        }.sortedByDescending { it.first }.take(limit.coerceIn(1, 12)).map { it.second }
    }

    @Synchronized
    fun summary(): String {
        val identities = readArray(KEY_IDENTITIES)
        val contexts = readArray(KEY_CONTEXTS)
        if (identities.length() == 0) return "The local identity/context graph is empty. Add only your own accounts and context when you explicitly want them linked."
        val accounts = (0 until identities.length()).mapNotNull { i ->
            identities.optJSONObject(i)?.let { "${it.optString("provider")}: ${it.optString("label")}" }
        }
        return "Local identity/context graph: ${identities.length()} explicitly linked account(s), ${contexts.length()} context record(s).\n" +
            accounts.joinToString("\n") { "- $it" } +
            "\nAll data remains on this device; no account discovery or token storage is performed."
    }

    @Synchronized
    fun clear() { prefs.edit().remove(KEY_IDENTITIES).remove(KEY_CONTEXTS).apply() }

    private fun readArray(key: String): JSONArray {
        val stored = prefs.getString(key, null) ?: return JSONArray()
        return runCatching { JSONArray(decrypt(stored)) }.getOrDefault(JSONArray())
    }
    private fun trimArray(array: JSONArray, max: Int) { while (array.length() > max) array.remove(0) }

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(
            KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return generator.generateKey()
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + cipher.iv.size + encrypted.size)
        combined[0] = cipher.iv.size.toByte()
        System.arraycopy(cipher.iv, 0, combined, 1, cipher.iv.size)
        System.arraycopy(encrypted, 0, combined, 1 + cipher.iv.size, encrypted.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(value: String): String {
        val combined = Base64.decode(value, Base64.NO_WRAP)
        require(combined.size > 2) { "Encrypted identity graph is invalid." }
        val ivSize = combined[0].toInt() and 0xff
        require(ivSize in 1..16 && combined.size > 1 + ivSize) { "Encrypted identity graph is invalid." }
        val iv = combined.copyOfRange(1, 1 + ivSize)
        val encrypted = combined.copyOfRange(1 + ivSize, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }

    private fun stableKey(provider: String, label: String): String {
        val raw = "$provider|${label.lowercase(Locale.US)}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }
    companion object {
        private const val KEY_IDENTITIES = "identities"
        private const val KEY_CONTEXTS = "contexts"
        private const val MAX_IDENTITIES = 30
        private const val MAX_CONTEXTS = 120
        private const val KEY_ALIAS = "jarvis_identity_context_graph_aes256"
        private val ALLOWED_PROVIDERS = setOf("github", "gmail", "reddit", "youtube", "meta", "linkedin", "other")
    }
}
