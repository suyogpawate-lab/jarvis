package com.example.ai

import com.example.data.ProviderApiKeys
import com.example.model.ChatMessage
import com.example.model.JarvisAiProvider
import com.example.model.JarvisSettings
import com.example.model.MemoryFact
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Exact native Android port of suyogpawate-lab/jarvis `agents/ai_provider.py`,
 * `agents/groq_keys.py`, and `agents/providers/groq.py`.
 *
 * Driven 100% by user-editable Engine Settings + AndroidKeyStore-encrypted keys (NO Termux):
 *  - Groq (multi-key rotation pool + SSE streaming)
 *  - Local AI (Ollama / LM Studio / LFM with compact local system prompt)
 *  - OmniRoute (OpenAI-compatible reasoning router)
 *  - Custom OpenAI-compatible provider (OpenRouter, OpenAI, DeepSeek, Together, Mistral, etc.)
 *  - Groq Whisper Turbo STT (`whisper-large-v3-turbo`) using the same rotated Groq key pool
 */
class JarvisProviderClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    private val testClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private val groqKeyCursor = AtomicInteger(0)

    data class ProviderStreamResult(
        val text: String,
        val providerLabel: String,
        val modelUsed: String,
        val usageSummary: String = ""
    )

    suspend fun streamChat(
        settings: JarvisSettings,
        apiKeys: ProviderApiKeys,
        prompt: String,
        recentMessages: List<ChatMessage>,
        memories: List<MemoryFact>,
        onPartialText: (String) -> Unit
    ): Result<ProviderStreamResult> = withContext(Dispatchers.IO) {
        when (settings.aiProvider) {
            JarvisAiProvider.GROQ -> streamGroqWithKeyPool(
                baseUrl = settings.groqBaseUrl.ifBlank { JarvisAiProvider.GROQ.defaultBaseUrl },
                keys = apiKeys.groqKeyList,
                model = settings.groqModel.ifBlank { JarvisAiProvider.GROQ.defaultModel },
                prompt = prompt,
                recentMessages = recentMessages,
                memories = memories,
                onPartialText = onPartialText
            )

            JarvisAiProvider.LOCAL -> streamOpenAiCompatible(
                providerName = "Local AI",
                baseUrl = settings.localBaseUrl.ifBlank { JarvisAiProvider.LOCAL.defaultBaseUrl },
                apiKey = apiKeys.localApiKey.ifBlank { "ollama" },
                model = settings.localModel.ifBlank { JarvisAiProvider.LOCAL.defaultModel },
                useCompactLocalPrompt = true,
                prompt = prompt,
                recentMessages = recentMessages,
                memories = memories,
                onPartialText = onPartialText
            )

            JarvisAiProvider.OMNIROUTE -> streamOpenAiCompatible(
                providerName = "OmniRoute",
                baseUrl = settings.omniRouteBaseUrl.ifBlank { JarvisAiProvider.OMNIROUTE.defaultBaseUrl },
                apiKey = apiKeys.omniRouteApiKey.ifBlank { "any-string" },
                model = settings.omniRouteModel.ifBlank { JarvisAiProvider.OMNIROUTE.defaultModel },
                useCompactLocalPrompt = false,
                prompt = prompt,
                recentMessages = recentMessages,
                memories = memories,
                onPartialText = onPartialText
            )

            JarvisAiProvider.CUSTOM -> streamOpenAiCompatible(
                providerName = settings.customProviderName.ifBlank { "Custom AI" },
                baseUrl = settings.customBaseUrl,
                apiKey = apiKeys.customApiKey,
                model = settings.customModel,
                useCompactLocalPrompt = false,
                prompt = prompt,
                recentMessages = recentMessages,
                memories = memories,
                onPartialText = onPartialText
            )
        }
    }

    /**
     * Live connection & credential test invoked from Engine Settings.
     * Verifies Base URL, API key auth, and model availability without logging any secret value.
     */
    suspend fun testConnection(
        settings: JarvisSettings,
        apiKeys: ProviderApiKeys
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val (label, rawBase, model, key) = when (settings.aiProvider) {
                JarvisAiProvider.GROQ -> {
                    val keys = apiKeys.groqKeyList
                    if (keys.isEmpty()) error("Add at least one Groq API key above before testing.")
                    Quad(
                        "Groq",
                        settings.groqBaseUrl.ifBlank { JarvisAiProvider.GROQ.defaultBaseUrl },
                        settings.groqModel.ifBlank { JarvisAiProvider.GROQ.defaultModel },
                        keys.first()
                    )
                }

                JarvisAiProvider.LOCAL -> Quad(
                    "Local AI",
                    settings.localBaseUrl.ifBlank { JarvisAiProvider.LOCAL.defaultBaseUrl },
                    settings.localModel.ifBlank { JarvisAiProvider.LOCAL.defaultModel },
                    apiKeys.localApiKey.ifBlank { "ollama" }
                )

                JarvisAiProvider.OMNIROUTE -> Quad(
                    "OmniRoute",
                    settings.omniRouteBaseUrl.ifBlank { JarvisAiProvider.OMNIROUTE.defaultBaseUrl },
                    settings.omniRouteModel.ifBlank { JarvisAiProvider.OMNIROUTE.defaultModel },
                    apiKeys.omniRouteApiKey.ifBlank { "any-string" }
                )

                JarvisAiProvider.CUSTOM -> Quad(
                    settings.customProviderName.ifBlank { "Custom AI" },
                    settings.customBaseUrl,
                    settings.customModel,
                    apiKeys.customApiKey
                )
            }

            val cleanBase = validateBaseUrl(label, rawBase)
            val cleanModel = model.trim()
            if (cleanModel.isEmpty()) error("$label model ID cannot be blank.")

            val startMs = System.currentTimeMillis()
            val payload = JSONObject()
                .put("model", cleanModel)
                .put(
                    "messages",
                    JSONArray().put(
                        JSONObject().put("role", "user").put("content", "Reply with OK.")
                    )
                )
                .put("stream", false)
                .put("max_tokens", 12)

            val reqBuilder = Request.Builder()
                .url("$cleanBase/chat/completions")
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))

            if (key.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $key")
            }

            testClient.newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val parsedMsg = runCatching {
                        JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
                    }.getOrDefault("")
                    error("$label HTTP ${resp.code}${if (parsedMsg.isNotBlank()) ": $parsedMsg" else ""}")
                }
                val latency = System.currentTimeMillis() - startMs
                val keyNote = if (settings.aiProvider == JarvisAiProvider.GROQ) {
                    " · ${apiKeys.groqKeyCount} key${if (apiKeys.groqKeyCount == 1) "" else "s"}"
                } else {
                    ""
                }
                "$label connected ($cleanModel$keyNote · ${latency}ms)"
            }
        }
    }

    /**
     * Exact native port of `agents/providers/groq.py`: tries configured keys in rotation order,
     * advancing automatically when a key fails or hits rate limits.
     */
    private fun streamGroqWithKeyPool(
        baseUrl: String,
        keys: List<String>,
        model: String,
        prompt: String,
        recentMessages: List<ChatMessage>,
        memories: List<MemoryFact>,
        onPartialText: (String) -> Unit
    ): Result<ProviderStreamResult> {
        if (keys.isEmpty()) {
            return Result.failure(
                IllegalStateException("No Groq API key configured in Engine Settings.")
            )
        }

        val total = keys.size
        val startIndex = (groqKeyCursor.get() % total + total) % total
        var lastError: Throwable? = null

        for (offset in 0 until total) {
            val index = (startIndex + offset) % total
            val attempt = streamOpenAiCompatible(
                providerName = "Groq",
                baseUrl = baseUrl,
                apiKey = keys[index],
                model = model,
                useCompactLocalPrompt = false,
                prompt = prompt,
                recentMessages = recentMessages,
                memories = memories,
                onPartialText = onPartialText
            )
            if (attempt.isSuccess) {
                groqKeyCursor.set(index)
                return attempt
            }
            lastError = attempt.exceptionOrNull()
        }

        groqKeyCursor.set((startIndex + 1) % total)
        return Result.failure(lastError ?: IOException("All configured Groq API keys failed."))
    }

    /**
     * Standalone Groq Whisper Turbo STT (`whisper-large-v3-turbo`) using 16kHz PCM WAV + key pool.
     * Runs completely without Termux.
     */
    suspend fun transcribeAudioWithGroqWhisper(
        wavBytes: ByteArray,
        groqBaseUrl: String,
        apiKeys: ProviderApiKeys
    ): Result<String> = withContext(Dispatchers.IO) {
        val keys = apiKeys.groqKeyList
        if (keys.isEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("Add a Groq API key in Engine Settings to use Groq Whisper STT.")
            )
        }

        val cleanBase = runCatching {
            validateBaseUrl("Groq", groqBaseUrl.ifBlank { JarvisAiProvider.GROQ.defaultBaseUrl })
        }.getOrElse { return@withContext Result.failure(it) }

        val total = keys.size
        val startIndex = (groqKeyCursor.get() % total + total) % total
        var lastError: Throwable? = null

        for (offset in 0 until total) {
            val index = (startIndex + offset) % total
            val res = runCatching {
                val multipart = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart(
                        "file",
                        "jarvis_cmd.wav",
                        wavBytes.toRequestBody("audio/wav".toMediaType())
                    )
                    .addFormDataPart("model", "whisper-large-v3-turbo")
                    .addFormDataPart("language", "en")
                    .addFormDataPart("response_format", "json")
                    .build()

                val req = Request.Builder()
                    .url("$cleanBase/audio/transcriptions")
                    .header("Authorization", "Bearer ${keys[index]}")
                    .post(multipart)
                    .build()

                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        error("Groq Whisper HTTP ${resp.code}")
                    }
                    JSONObject(body).optString("text", "").trim()
                }
            }
            if (res.isSuccess) {
                groqKeyCursor.set(index)
                return@withContext res
            }
            lastError = res.exceptionOrNull()
        }

        groqKeyCursor.set((startIndex + 1) % total)
        Result.failure(lastError ?: IOException("Groq Whisper transcription failed."))
    }

    private fun streamOpenAiCompatible(
        providerName: String,
        baseUrl: String,
        apiKey: String,
        model: String,
        useCompactLocalPrompt: Boolean,
        prompt: String,
        recentMessages: List<ChatMessage>,
        memories: List<MemoryFact>,
        onPartialText: (String) -> Unit
    ): Result<ProviderStreamResult> = runCatching {
        val cleanBase = validateBaseUrl(providerName, baseUrl)
        val cleanModel = model.trim()
        if (cleanModel.isEmpty()) {
            error("$providerName model ID is blank.")
        }

        val messagesArray = buildMessagesPayload(
            prompt = prompt,
            recentMessages = recentMessages,
            memories = memories,
            useCompactLocalPrompt = useCompactLocalPrompt
        )

        val payload = JSONObject()
            .put("model", cleanModel)
            .put("messages", messagesArray)
            .put("stream", true)
            .put("temperature", 0.6)
            .put("max_tokens", 700)

        if (providerName == "Groq") {
            payload.put("stream_options", JSONObject().put("include_usage", true))
        }

        val reqBuilder = Request.Builder()
            .url("$cleanBase/chat/completions")
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))

        if (apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer $apiKey")
        }

        val accumulated = StringBuilder()
        var usageSummary = ""

        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string().orEmpty().take(240)
                val parsedMsg = runCatching {
                    JSONObject(errBody).optJSONObject("error")?.optString("message").orEmpty()
                }.getOrDefault("")
                error("$providerName HTTP ${resp.code}${if (parsedMsg.isNotBlank()) ": $parsedMsg" else ""}")
            }

            val contentType = resp.header("Content-Type").orEmpty().lowercase(Locale.US)
            if (contentType.contains("application/json")) {
                val raw = resp.body?.string().orEmpty()
                val json = JSONObject(raw)
                val text = json.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    .orEmpty()
                    .trim()
                if (text.isNotEmpty()) {
                    accumulated.append(text)
                    onPartialText(text)
                }
                usageSummary = formatUsage(providerName, cleanModel, json.optJSONObject("usage"))
            } else {
                val source = resp.body?.source() ?: error("$providerName returned empty stream.")
                while (!source.exhausted()) {
                    val line = source.readUtf8Line() ?: break
                    val trimmed = line.trim()
                    if (!trimmed.startsWith("data:")) continue
                    val dataStr = trimmed.removePrefix("data:").trim()
                    if (dataStr == "[DONE]" || dataStr.isEmpty()) break

                    val chunk = runCatching { JSONObject(dataStr) }.getOrNull() ?: continue
                    val choice = chunk.optJSONArray("choices")?.optJSONObject(0)
                    val delta = choice?.optJSONObject("delta")?.optString("content").orEmpty()
                    if (delta.isNotEmpty()) {
                        accumulated.append(delta)
                        onPartialText(accumulated.toString())
                    }
                    val usage = chunk.optJSONObject("usage")
                        ?: chunk.optJSONObject("x_groq")?.optJSONObject("usage")
                    if (usage != null) {
                        usageSummary = formatUsage(providerName, cleanModel, usage)
                    }
                }
            }
        }

        val finalText = accumulated.toString().trim()
        if (finalText.isEmpty()) {
            error("$providerName returned an empty response.")
        }

        ProviderStreamResult(
            text = finalText,
            providerLabel = providerName.lowercase(Locale.US),
            modelUsed = cleanModel,
            usageSummary = usageSummary
        )
    }

    private fun validateBaseUrl(providerName: String, raw: String): String {
        val clean = raw.trim().trimEnd('/')
        val uri = runCatching { URI(clean) }.getOrNull()
            ?: error("$providerName base URL is malformed.")
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        if (scheme != "http" && scheme != "https") {
            error("$providerName base URL must start with https:// or http://")
        }
        if (uri.host.isNullOrBlank()) {
            error("$providerName base URL is missing a valid host.")
        }
        return clean
    }

    private fun buildMessagesPayload(
        prompt: String,
        recentMessages: List<ChatMessage>,
        memories: List<MemoryFact>,
        useCompactLocalPrompt: Boolean
    ): JSONArray {
        val nowStamp = SimpleDateFormat("EEEE, MMM d, yyyy h:mm a", Locale.US).format(Date())
        val systemText = if (useCompactLocalPrompt) {
            "You are JARVIS, a concise and reliable personal AI assistant. " +
                "Stay grounded in the ongoing conversation history and permanent user memories below. " +
                "Resolve pronouns ('it', 'that', 'he', 'she', 'they', 'there') using previous turns. " +
                "Preserve names, numbers, preferences, and constraints. If essential context is missing, ask one clear question. " +
                "Never claim to have performed device actions, sent messages, or changed files unless explicitly confirmed. " +
                "Local time: $nowStamp."
        } else {
            "You are JARVIS, a calm, concise, highly capable personal AI assistant running natively on Android. " +
                "Reply in crisp, natural, voice-friendly plain prose (2 to 4 short sentences, ideally under 99 words unless the user asks for detail). " +
                "Avoid markdown tables, heavy bullet symbols, or robotic disclaimers so replies sound natural when spoken aloud. " +
                "ALWAYS maintain full continuity with the previous turns in this conversation and use the user's permanent memories accurately. " +
                "If the user shares a lasting personal fact, preference, relationship, contact number, or ongoing project detail worth remembering permanently across future sessions, " +
                "you may append [REMEMBER|personal|<short fact>] or [REMEMBER|project|<short fact>] on its own line at the very end (hidden from the user). " +
                "Local time: $nowStamp."
        }

        val arr = JSONArray()
        arr.put(JSONObject().put("role", "system").put("content", systemText))

        if (memories.isNotEmpty()) {
            val memBlock = memories.takeLast(30).joinToString("\n") { "- [${it.scope}] ${it.text}" }
            arr.put(
                JSONObject()
                    .put("role", "system")
                    .put("content", "PERMANENT USER MEMORY (verified facts about the user — use these naturally):\n$memBlock")
            )
        }

        val historyLimit = if (useCompactLocalPrompt) 12 else 24
        val cleanedTurns = mutableListOf<Pair<String, String>>()
        recentMessages
            .filter {
                (it.role == "user" || it.role == "assistant") &&
                    it.text.isNotBlank() &&
                    it.text != "Thinking…"
            }
            .takeLast(historyLimit)
            .forEach { msg ->
                val content = msg.text.trim().take(1400)
                // Merge consecutive same-role messages so strict alternating-turn APIs never lose context
                if (cleanedTurns.isNotEmpty() && cleanedTurns.last().first == msg.role) {
                    val prev = cleanedTurns.removeAt(cleanedTurns.lastIndex)
                    if (!prev.second.equals(content, ignoreCase = true)) {
                        cleanedTurns.add(prev.first to "${prev.second}\n$content")
                    } else {
                        cleanedTurns.add(prev)
                    }
                } else {
                    cleanedTurns.add(msg.role to content)
                }
            }

        // Prevent duplicating the current user prompt as two consecutive user turns
        val trimmedPrompt = prompt.trim()
        if (cleanedTurns.isNotEmpty() && cleanedTurns.last().first == "user") {
            val lastUserText = cleanedTurns.last().second
            if (lastUserText.equals(trimmedPrompt, ignoreCase = true) ||
                trimmedPrompt.endsWith(lastUserText, ignoreCase = true)
            ) {
                cleanedTurns.removeAt(cleanedTurns.lastIndex)
            }
        }

        cleanedTurns.forEach { (role, content) ->
            arr.put(JSONObject().put("role", role).put("content", content))
        }

        arr.put(JSONObject().put("role", "user").put("content", trimmedPrompt))
        return arr
    }

    private fun formatUsage(provider: String, model: String, usage: JSONObject?): String {
        if (usage == null) return ""
        val promptTok = usage.optInt("prompt_tokens", -1)
        val compTok = usage.optInt("completion_tokens", -1)
        val totalTok = usage.optInt("total_tokens", -1)
        return if (totalTok >= 0) {
            "$provider · $model · in $promptTok / out $compTok / total $totalTok"
        } else {
            ""
        }
    }

    private data class Quad(
        val label: String,
        val baseUrl: String,
        val model: String,
        val apiKey: String
    )
}
