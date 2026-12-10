package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.ChatMessage
import com.example.model.JarvisAiProvider
import com.example.model.JarvisSettings
import com.example.model.JarvisThemeId
import com.example.model.MemoryFact
import com.example.model.SttEngine
import com.example.model.TtsProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private val Context.jarvisDataStore: DataStore<Preferences> by preferencesDataStore(name = "jarvis_settings")

class JarvisSettingsRepository(private val context: Context) {

    private object Keys {
        val AI_PROVIDER = stringPreferencesKey("ai_provider")
        val GROQ_BASE_URL = stringPreferencesKey("groq_base_url")
        val GROQ_MODEL = stringPreferencesKey("groq_model")
        val LOCAL_BASE_URL = stringPreferencesKey("local_base_url")
        val LOCAL_MODEL = stringPreferencesKey("local_model")
        val OMNIROUTE_BASE_URL = stringPreferencesKey("omniroute_base_url")
        val OMNIROUTE_MODEL = stringPreferencesKey("omniroute_model")
        val CUSTOM_PROVIDER_NAME = stringPreferencesKey("custom_provider_name")
        val CUSTOM_BASE_URL = stringPreferencesKey("custom_base_url")
        val CUSTOM_MODEL = stringPreferencesKey("custom_model")
        val SYSTEM_PROMPT = stringPreferencesKey("system_prompt")
        val TTS_PROVIDER = stringPreferencesKey("tts_provider")
        val TTS_SPEED = floatPreferencesKey("tts_speed")
        val TTS_PITCH = floatPreferencesKey("tts_pitch")
        val EDGE_VOICE = stringPreferencesKey("edge_voice_name")
        val KITTEN_VOICE = stringPreferencesKey("kitten_voice")
        val KOKORO_VOICE = stringPreferencesKey("kokoro_voice")
        val SHERPA_VOICE = stringPreferencesKey("sherpa_voice")
        val PIPER_VOICE = stringPreferencesKey("piper_voice")
        val PHONON_VOICE = stringPreferencesKey("phonon_voice")
        val PHONON_BASE_URL = stringPreferencesKey("phonon_base_url")
        val NATIVE_VOICE = stringPreferencesKey("native_voice_name")
        val STT_ENGINE = stringPreferencesKey("stt_engine")
        val THEME_ID = stringPreferencesKey("theme_id")
        val HANDS_FREE_WAKE = booleanPreferencesKey("hands_free_wake_word")
        val WAKE_PHRASE = stringPreferencesKey("wake_word_phrase")
        val AUTO_SPEAK = booleanPreferencesKey("auto_speak_replies")
        val STRIP_WAKE = booleanPreferencesKey("strip_wake_word")
        val AUTO_TAIL = booleanPreferencesKey("auto_tail_logs")
        val FALLBACK_TTS = booleanPreferencesKey("fallback_android_tts")
        val MEMORIES_JSON = stringPreferencesKey("memories_json")
        val CHAT_HISTORY_JSON = stringPreferencesKey("chat_history_json")
    }

    val settingsFlow: Flow<JarvisSettings> = context.jarvisDataStore.data.map { prefs ->
        JarvisSettings(
            aiProvider = JarvisAiProvider.fromEnv(prefs[Keys.AI_PROVIDER]),
            groqBaseUrl = prefs[Keys.GROQ_BASE_URL]?.takeIf { it.isNotBlank() } ?: "https://api.groq.com/openai/v1",
            groqModel = prefs[Keys.GROQ_MODEL]?.takeIf { it.isNotBlank() } ?: "openai/gpt-oss-120b",
            localBaseUrl = prefs[Keys.LOCAL_BASE_URL]?.takeIf { it.isNotBlank() } ?: "http://127.0.0.1:11434/v1",
            localModel = prefs[Keys.LOCAL_MODEL]?.takeIf { it.isNotBlank() } ?: "jarvis-lfm",
            omniRouteBaseUrl = prefs[Keys.OMNIROUTE_BASE_URL]?.takeIf { it.isNotBlank() } ?: JarvisAiProvider.OMNIROUTE.defaultBaseUrl,
            omniRouteModel = prefs[Keys.OMNIROUTE_MODEL]?.takeIf { it.isNotBlank() } ?: "auto/best-reasoning",
            customProviderName = prefs[Keys.CUSTOM_PROVIDER_NAME]?.takeIf { it.isNotBlank() } ?: "Custom AI",
            customBaseUrl = prefs[Keys.CUSTOM_BASE_URL] ?: "",
            customModel = prefs[Keys.CUSTOM_MODEL] ?: "",
            systemPrompt = prefs[Keys.SYSTEM_PROMPT]?.takeIf { it.isNotBlank() } ?: com.example.model.DEFAULT_JARVIS_SYSTEM_PROMPT,
            ttsProvider = TtsProvider.fromEnv(prefs[Keys.TTS_PROVIDER]),
            ttsSpeed = (prefs[Keys.TTS_SPEED] ?: 1.0f).coerceIn(0.6f, 1.6f),
            ttsPitch = (prefs[Keys.TTS_PITCH] ?: 1.0f).coerceIn(0.6f, 1.6f),
            edgeVoiceName = prefs[Keys.EDGE_VOICE]?.takeIf { it.isNotBlank() } ?: "en-GB-RyanNeural",
            kittenVoice = prefs[Keys.KITTEN_VOICE]?.takeIf { it.isNotBlank() } ?: "otis_en",
            kokoroVoice = prefs[Keys.KOKORO_VOICE]?.takeIf { it.isNotBlank() } ?: "am_eric",
            sherpaVoice = prefs[Keys.SHERPA_VOICE]?.takeIf { it.isNotBlank() } ?: "alan",
            piperVoice = prefs[Keys.PIPER_VOICE]?.takeIf { it.isNotBlank() }
                ?: when (prefs[Keys.TTS_PROVIDER]?.trim()?.lowercase(Locale.US)) {
                    "sherpa", "say" -> when (prefs[Keys.SHERPA_VOICE]?.trim()?.lowercase(Locale.US)) {
                        "bryce" -> "en_US-bryce-medium"
                        else -> "en_GB-alan-medium"
                    }
                    else -> "en_GB-alan-medium"
                },
            phononVoice = prefs[Keys.PHONON_VOICE]?.takeIf { it.isNotBlank() } ?: "edwin",
            phononBaseUrl = prefs[Keys.PHONON_BASE_URL]?.takeIf { it.isNotBlank() } ?: "",
            nativeVoiceName = prefs[Keys.NATIVE_VOICE] ?: "",
            sttEngine = SttEngine.fromId(prefs[Keys.STT_ENGINE]),
            themeId = JarvisThemeId.fromWire(prefs[Keys.THEME_ID]),
            handsFreeWakeWord = prefs[Keys.HANDS_FREE_WAKE] ?: false,
            wakeWordPhrase = prefs[Keys.WAKE_PHRASE] ?: "jarvis",
            autoSpeakReplies = prefs[Keys.AUTO_SPEAK] ?: true,
            stripWakeWord = prefs[Keys.STRIP_WAKE] ?: true,
            autoTailLogs = prefs[Keys.AUTO_TAIL] ?: true,
            fallbackAndroidTts = prefs[Keys.FALLBACK_TTS] ?: true
        )
    }

    val memoriesFlow: Flow<List<MemoryFact>> = context.jarvisDataStore.data.map { prefs ->
        parseMemories(prefs[Keys.MEMORIES_JSON])
    }

    val chatHistoryFlow: Flow<List<ChatMessage>> = context.jarvisDataStore.data.map { prefs ->
        parseChatHistory(prefs[Keys.CHAT_HISTORY_JSON])
    }

    suspend fun updateAiProvider(provider: JarvisAiProvider) {
        context.jarvisDataStore.edit { it[Keys.AI_PROVIDER] = provider.envKey }
    }

    suspend fun updateAiProviderConfig(
        groqBaseUrl: String,
        groqModel: String,
        localBaseUrl: String,
        localModel: String,
        omniRouteBaseUrl: String,
        omniRouteModel: String,
        customProviderName: String,
        customBaseUrl: String,
        customModel: String
    ) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.GROQ_BASE_URL] = groqBaseUrl.trim().trimEnd('/').ifEmpty { "https://api.groq.com/openai/v1" }
            prefs[Keys.GROQ_MODEL] = groqModel.trim().ifEmpty { "openai/gpt-oss-120b" }
            prefs[Keys.LOCAL_BASE_URL] = localBaseUrl.trim().trimEnd('/').ifEmpty { "http://127.0.0.1:11434/v1" }
            prefs[Keys.LOCAL_MODEL] = localModel.trim().ifEmpty { "jarvis-lfm" }
            prefs[Keys.OMNIROUTE_BASE_URL] = omniRouteBaseUrl.trim().trimEnd('/').ifEmpty { JarvisAiProvider.OMNIROUTE.defaultBaseUrl }
            prefs[Keys.OMNIROUTE_MODEL] = omniRouteModel.trim().ifEmpty { "auto/best-reasoning" }
            prefs[Keys.CUSTOM_PROVIDER_NAME] = customProviderName.trim().ifEmpty { "Custom AI" }
            prefs[Keys.CUSTOM_BASE_URL] = customBaseUrl.trim().trimEnd('/')
            prefs[Keys.CUSTOM_MODEL] = customModel.trim()
        }
    }

    suspend fun updateSystemPrompt(prompt: String) {
        val clean = prompt.trim()
        require(clean.isNotBlank()) { "System prompt cannot be empty." }
        require(clean.length <= 20000) { "System prompt must be 20,000 characters or fewer." }
        context.jarvisDataStore.edit { it[Keys.SYSTEM_PROMPT] = clean }
    }

    suspend fun updateTheme(theme: JarvisThemeId) {
        context.jarvisDataStore.edit { it[Keys.THEME_ID] = theme.wireName }
    }

    suspend fun updateTtsProvider(provider: TtsProvider) {
        context.jarvisDataStore.edit { it[Keys.TTS_PROVIDER] = provider.envKey }
    }

    suspend fun updateTtsParameters(speed: Float, pitch: Float) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.TTS_SPEED] = speed.coerceIn(0.6f, 1.6f)
            prefs[Keys.TTS_PITCH] = pitch.coerceIn(0.6f, 1.6f)
        }
    }

    suspend fun updateEdgeVoiceName(voiceName: String) {
        context.jarvisDataStore.edit { it[Keys.EDGE_VOICE] = voiceName.trim().ifEmpty { "en-GB-RyanNeural" } }
    }

    suspend fun updateKittenVoice(voice: String) {
        context.jarvisDataStore.edit { it[Keys.KITTEN_VOICE] = voice.trim().ifEmpty { "otis_en" } }
    }

    suspend fun updateKokoroVoice(voice: String) {
        context.jarvisDataStore.edit { it[Keys.KOKORO_VOICE] = voice.trim().ifEmpty { "am_eric" } }
    }

    suspend fun updateSherpaVoice(voice: String) {
        context.jarvisDataStore.edit { it[Keys.SHERPA_VOICE] = voice.trim().ifEmpty { "alan" } }
    }

    suspend fun updatePiperVoice(voice: String) {
        context.jarvisDataStore.edit { it[Keys.PIPER_VOICE] = voice.trim().ifEmpty { "en_GB-alan-medium" } }
    }

    suspend fun updatePhononConfig(voice: String, baseUrl: String) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.PHONON_VOICE] = voice.trim().ifEmpty { "edwin" }
            prefs[Keys.PHONON_BASE_URL] = baseUrl.trim().trimEnd('/').ifEmpty { "" }
        }
    }

    suspend fun updateNativeVoiceName(voiceName: String) {
        context.jarvisDataStore.edit { it[Keys.NATIVE_VOICE] = voiceName }
    }

    suspend fun updateSttEngine(engine: SttEngine) {
        context.jarvisDataStore.edit { it[Keys.STT_ENGINE] = engine.id }
    }

    suspend fun updateToggles(
        autoSpeakReplies: Boolean? = null,
        stripWakeWord: Boolean? = null,
        autoTailLogs: Boolean? = null,
        fallbackAndroidTts: Boolean? = null,
        handsFreeWakeWord: Boolean? = null
    ) {
        context.jarvisDataStore.edit { prefs ->
            autoSpeakReplies?.let { prefs[Keys.AUTO_SPEAK] = it }
            stripWakeWord?.let { prefs[Keys.STRIP_WAKE] = it }
            autoTailLogs?.let { prefs[Keys.AUTO_TAIL] = it }
            fallbackAndroidTts?.let { prefs[Keys.FALLBACK_TTS] = it }
            handsFreeWakeWord?.let { prefs[Keys.HANDS_FREE_WAKE] = it }
        }
    }

    suspend fun saveChatHistory(messages: List<ChatMessage>) {
        val persistable = messages
            .filter { (it.role == "user" || it.role == "assistant") && it.text.isNotBlank() && it.text != "Thinking…" }
            .takeLast(40)
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.CHAT_HISTORY_JSON] = encodeChatHistory(persistable)
        }
    }

    suspend fun clearChatHistory() {
        context.jarvisDataStore.edit { prefs ->
            prefs.remove(Keys.CHAT_HISTORY_JSON)
        }
    }

    suspend fun addMemory(scope: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        context.jarvisDataStore.edit { prefs ->
            val current = parseMemories(prefs[Keys.MEMORIES_JSON]).toMutableList()
            val normalized = clean.lowercase(Locale.US)
            val alreadyExists = current.any {
                it.text.trim().lowercase(Locale.US) == normalized
            }
            if (alreadyExists) return@edit
            current.add(
                MemoryFact(
                    id = "mem_${System.currentTimeMillis()}_${current.size}",
                    scope = scope,
                    text = clean,
                    createdAtMs = System.currentTimeMillis()
                )
            )
            prefs[Keys.MEMORIES_JSON] = encodeMemories(current.takeLast(120))
        }
    }

    suspend fun clearMemories(scope: String? = null) {
        context.jarvisDataStore.edit { prefs ->
            val remaining = if (scope == null) {
                emptyList()
            } else {
                parseMemories(prefs[Keys.MEMORIES_JSON]).filterNot { it.scope.equals(scope, ignoreCase = true) }
            }
            prefs[Keys.MEMORIES_JSON] = encodeMemories(remaining)
        }
    }

    private fun parseChatHistory(raw: String?): List<ChatMessage> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val role = o.optString("role", "")
                    val text = o.optString("text", "")
                    if ((role == "user" || role == "assistant") && text.isNotBlank()) {
                        add(
                            ChatMessage(
                                id = o.optString("id", "c_$i"),
                                role = role,
                                text = text,
                                timestampMs = o.optLong("ts", 0L),
                                transport = o.optString("transport", ""),
                                latencyMs = o.optLong("latencyMs", 0L)
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun encodeChatHistory(list: List<ChatMessage>): String {
        val arr = JSONArray()
        list.forEach { m ->
            arr.put(
                JSONObject()
                    .put("id", m.id)
                    .put("role", m.role)
                    .put("text", m.text.take(2000))
                    .put("ts", m.timestampMs)
                    .put("transport", m.transport)
                    .put("latencyMs", m.latencyMs)
            )
        }
        return arr.toString()
    }

    private fun parseMemories(raw: String?): List<MemoryFact> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        MemoryFact(
                            id = o.optString("id", "m_$i"),
                            scope = o.optString("scope", "personal"),
                            text = o.optString("text", ""),
                            createdAtMs = o.optLong("createdAtMs", 0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun encodeMemories(list: List<MemoryFact>): String {
        val arr = JSONArray()
        list.forEach { m ->
            arr.put(
                JSONObject()
                    .put("id", m.id)
                    .put("scope", m.scope)
                    .put("text", m.text)
                    .put("createdAtMs", m.createdAtMs)
            )
        }
        return arr.toString()
    }
}
