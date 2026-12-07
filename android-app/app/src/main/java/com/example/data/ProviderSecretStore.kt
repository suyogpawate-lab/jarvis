package com.example.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * In-app user-configured API credentials for AI providers.
 * Stored exclusively on-device, encrypted at rest using Android Keystore AES-256-GCM.
 */
data class ProviderApiKeys(
    val groqKeysRaw: String = "",
    val localApiKey: String = "",
    val omniRouteApiKey: String = "",
    val customApiKey: String = ""
) {
    val groqKeyList: List<String>
        get() = parseKeyPool(groqKeysRaw)

    val groqKeyCount: Int
        get() = groqKeyList.size

    companion object {
        fun parseKeyPool(raw: String): List<String> {
            val tokens = raw.split(Regex("[,;\\s]+"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val seen = LinkedHashSet<String>()
            tokens.forEach { seen.add(it) }
            return seen.toList()
        }
    }
}

/**
 * Encrypts and persists user-entered AI provider API keys on-device using hardware-backed
 * AndroidKeyStore AES-256-GCM (Android 10+ / API 29+).
 * Excluded from Android Auto Backup and device transfer via backup_rules.xml / data_extraction_rules.xml.
 */
class ProviderSecretStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _keys = MutableStateFlow(loadAll())
    val keysFlow: StateFlow<ProviderApiKeys> = _keys.asStateFlow()

    fun currentKeys(): ProviderApiKeys = _keys.value

    fun saveAll(
        groqKeysRaw: String? = null,
        localApiKey: String? = null,
        omniRouteApiKey: String? = null,
        customApiKey: String? = null
    ) {
        val current = _keys.value
        val updated = ProviderApiKeys(
            groqKeysRaw = groqKeysRaw?.trim() ?: current.groqKeysRaw,
            localApiKey = localApiKey?.trim() ?: current.localApiKey,
            omniRouteApiKey = omniRouteApiKey?.trim() ?: current.omniRouteApiKey,
            customApiKey = customApiKey?.trim() ?: current.customApiKey
        )

        val editor = prefs.edit()
        writeEncrypted(editor, KEY_GROQ, updated.groqKeysRaw)
        writeEncrypted(editor, KEY_LOCAL, updated.localApiKey)
        writeEncrypted(editor, KEY_OMNIROUTE, updated.omniRouteApiKey)
        writeEncrypted(editor, KEY_CUSTOM, updated.customApiKey)
        editor.apply()

        _keys.value = updated
    }

    fun clearKey(slot: String) {
        when (slot) {
            KEY_GROQ -> saveAll(groqKeysRaw = "")
            KEY_LOCAL -> saveAll(localApiKey = "")
            KEY_OMNIROUTE -> saveAll(omniRouteApiKey = "")
            KEY_CUSTOM -> saveAll(customApiKey = "")
        }
    }

    private val _connectedConnectors = MutableStateFlow(loadConnectedConnectorIds())
    val connectedConnectorsFlow: StateFlow<Set<String>> = _connectedConnectors.asStateFlow()

    private val _gmailAddress = MutableStateFlow(readDecrypted(KEY_GMAIL_ADDRESS))
    val gmailAddressFlow: StateFlow<String> = _gmailAddress.asStateFlow()

    fun getGmailAddress(): String = _gmailAddress.value

    fun saveGmailCredentials(email: String, appPasswordOrToken: String) {
        val cleanEmail = email.trim()
        val cleanSecret = appPasswordOrToken.trim()
        val editor = prefs.edit()
        writeEncrypted(editor, KEY_GMAIL_ADDRESS, cleanEmail)
        if (cleanSecret.isNotEmpty()) {
            writeEncrypted(editor, connectorPrefKey("google"), cleanSecret)
        }
        editor.apply()
        _gmailAddress.value = cleanEmail
        _connectedConnectors.value = loadConnectedConnectorIds()
    }

    fun getBaileysBridgeToken(): String = readDecrypted(KEY_BAILEYS_TOKEN)

    fun saveBaileysBridgeToken(token: String) {
        val editor = prefs.edit()
        writeEncrypted(editor, KEY_BAILEYS_TOKEN, token.trim())
        editor.apply()
    }

    fun getConnectorToken(connectorKey: String): String =
        readDecrypted(connectorPrefKey(connectorKey))

    fun saveConnectorToken(connectorKey: String, token: String) {
        val clean = token.trim()
        val editor = prefs.edit()
        writeEncrypted(editor, connectorPrefKey(connectorKey), clean)
        editor.apply()
        _connectedConnectors.value = loadConnectedConnectorIds()
    }

    fun clearConnectorToken(connectorKey: String) {
        val editor = prefs.edit().remove(connectorPrefKey(connectorKey))
        if (connectorKey.equals("google", ignoreCase = true)) {
            editor.remove(KEY_GMAIL_ADDRESS)
            _gmailAddress.value = ""
        }
        editor.apply()
        _connectedConnectors.value = loadConnectedConnectorIds()
    }

    private fun connectorPrefKey(connectorKey: String): String =
        "${CONNECTOR_PREFIX}${connectorKey.trim().lowercase()}"

    private fun loadConnectedConnectorIds(): Set<String> =
        prefs.all.keys
            .filter { it.startsWith(CONNECTOR_PREFIX) }
            .mapNotNull { prefKey ->
                val id = prefKey.removePrefix(CONNECTOR_PREFIX)
                val secretPresent = readDecrypted(prefKey).isNotBlank()
                if (!secretPresent) return@mapNotNull null
                if (id == "google") {
                    val token = readDecrypted(prefKey)
                    val isOAuthBearer = token.startsWith("ya29.")
                    if (isOAuthBearer || readDecrypted(KEY_GMAIL_ADDRESS).contains("@")) id else null
                } else {
                    id
                }
            }
            .toSet()

    private fun loadAll(): ProviderApiKeys = ProviderApiKeys(
        groqKeysRaw = readDecrypted(KEY_GROQ),
        localApiKey = readDecrypted(KEY_LOCAL),
        omniRouteApiKey = readDecrypted(KEY_OMNIROUTE),
        customApiKey = readDecrypted(KEY_CUSTOM)
    )

    private fun writeEncrypted(editor: android.content.SharedPreferences.Editor, key: String, plaintext: String) {
        if (plaintext.isEmpty()) {
            editor.remove(key)
            return
        }
        val encoded = runCatching { encrypt(plaintext) }.getOrNull() ?: return
        editor.putString(key, encoded)
    }

    private fun readDecrypted(key: String): String {
        val stored = prefs.getString(key, null) ?: return ""
        return runCatching { decrypt(stored) }.getOrDefault("")
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + ciphertext.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        if (combined.size < 2) return ""
        val ivLen = combined[0].toInt() and 0xFF
        if (ivLen <= 0 || combined.size <= 1 + ivLen) return ""
        val iv = combined.copyOfRange(1, 1 + ivLen)
        val ciphertext = combined.copyOfRange(1 + ivLen, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        val plainBytes = cipher.doFinal(ciphertext)
        return String(plainBytes, Charsets.UTF_8)
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "jarvis_provider_keys_aes256_gcm"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        const val PREFS_NAME = "jarvis_provider_secrets"

        const val KEY_GROQ = "enc_groq_keys"
        const val KEY_LOCAL = "enc_local_key"
        const val KEY_OMNIROUTE = "enc_omniroute_key"
        const val KEY_CUSTOM = "enc_custom_key"
        const val KEY_GMAIL_ADDRESS = "enc_gmail_address"
        const val KEY_BAILEYS_TOKEN = "enc_baileys_bridge_token"
        private const val CONNECTOR_PREFIX = "enc_connector_"
    }
}
