package com.example.voice

import android.content.Context
import com.example.model.TtsProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

data class TtsPackStatus(
    val provider: TtsProvider,
    val installed: Boolean,
    val sizeMb: Float = 0f
)

data class TtsDownloadProgress(
    val provider: TtsProvider,
    val fraction: Float,
    val detail: String
)

/**
 * Manages on-demand HTTPS downloads and local storage for all neural ONNX TTS packs
 * from `suyogpawate-lab/jarvis` directly inside Android `filesDir/jarvis_tts_models/`
 * (ZERO Termux, ZERO Python, ZERO external storage permissions).
 */
class TtsModelManager(context: Context) {

    private val rootDir: File = File(context.filesDir, "jarvis_tts_models").apply { mkdirs() }
    @Volatile private var cachedKokoroV11VoiceIds: Set<String>? = null
    @Volatile private var cachedPhononVoiceIds: Map<String, String>? = null

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private data class AssetSpec(
        val relativePath: String,
        val url: String,
        val minBytes: Long,
        val label: String
    )

    fun sharedG2pLexiconFile(): File = File(rootDir, "shared/cmu_misaki_us.json")
    fun phononModelDir(): File = File(rootDir, "phonon")

    fun kittenModelFile(): File = File(rootDir, "kitten/kitten_tts_2_pico_en.onnx")
    fun kittenVoicesFile(): File = File(rootDir, "kitten/voices_en.npz")
    fun kittenVocabFile(): File = File(rootDir, "kitten/vocab.json")

    fun kokoroModelFile(voiceId: String = "am_eric"): File {
        val family = if (usesKokoroV11Model(voiceId)) "kokoro-v1.1-zh.int8.onnx" else "kokoro-v1.0.int8.onnx"
        return File(rootDir, "kokoro/$family")
    }

    fun kokoroV1VoicesFile(): File = File(rootDir, "kokoro/voices-v1.0.bin")
    fun kokoroV11VoicesFile(): File = File(rootDir, "kokoro/voices-v1.1-zh.bin")

    fun kokoroVoicesFile(voiceId: String = "am_eric"): File {
        val v11Ids = cachedKokoroV11VoiceIds ?: synchronized(this) {
            cachedKokoroV11VoiceIds ?: NpzVoiceReader.listVoiceNames(kokoroV11VoicesFile()).toSet()
                .also { cachedKokoroV11VoiceIds = it }
        }
        return if (voiceId.trim() in v11Ids) kokoroV11VoicesFile() else kokoroV1VoicesFile()
    }

    fun kokoroAllVoiceNames(): List<String> {
        val v11 = NpzVoiceReader.listVoiceNames(kokoroV11VoicesFile())
        cachedKokoroV11VoiceIds = v11.toSet()
        return (NpzVoiceReader.listVoiceNames(kokoroV1VoicesFile()) + v11)
            .filter { id ->
                id.startsWith("af_") || id.startsWith("am_") ||
                    id.startsWith("bf_") || id.startsWith("bm_")
            }
            .distinct()
            .sorted()
    }

    private fun usesKokoroV11Model(voiceId: String): Boolean {
        val id = voiceId.trim().lowercase(Locale.US)
        return id.startsWith("zf_") || id.startsWith("zm_") ||
            id in setOf("af_maple", "af_sol", "bf_vale")
    }

    fun piperModelFile(voiceId: String): File {
        val safe = sanitizeVoiceId(voiceId)
        return File(rootDir, "piper/$safe.onnx")
    }

    fun piperConfigFile(voiceId: String): File {
        val safe = sanitizeVoiceId(voiceId)
        return File(rootDir, "piper/$safe.onnx.json")
    }

    suspend fun fetchPiperVoiceCatalog(): List<VoicePresetOption> = withContext(Dispatchers.IO) {
        runCatching {
            val cacheFile = safeChild("piper/voices.json")
            val catalogText = if (cacheFile.isFile && cacheFile.length() > 1_000L) {
                cacheFile.readText(Charsets.UTF_8)
            } else {
                val url = "https://huggingface.co/rhasspy/piper-voices/resolve/v1.0.0/voices.json"
                val request = Request.Builder().url(url).header("User-Agent", "JARVIS-Android-TTS/1.0").get().build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) error("Piper voice catalogue HTTP ${response.code}")
                    response.body?.string().orEmpty().also { raw ->
                        require(raw.isNotBlank()) { "Piper voice catalogue response was empty." }
                        cacheFile.parentFile?.mkdirs()
                        cacheFile.writeText(raw, Charsets.UTF_8)
                    }
                }
            }
            val catalog = JSONObject(catalogText)
            val result = mutableListOf<VoicePresetOption>()
                val keys = catalog.keys()
                while (keys.hasNext()) {
                    val id = keys.next()
                    val item = catalog.optJSONObject(id) ?: continue
                    val language = item.optJSONObject("language") ?: continue
                    val files = item.optJSONObject("files") ?: continue
                    val fileKeys = files.keys()
                    var hasOnnx = false
                    while (fileKeys.hasNext()) {
                        if (fileKeys.next().endsWith(".onnx")) { hasOnnx = true; break }
                    }
                    if (!hasOnnx) continue
                    val locale = language.optString("code").ifBlank { id.substringBefore("-") }
                    // This Android phonemizer is English Misaki/eSpeak IPA. Do not offer
                    // non-English Piper models until matching language G2P is bundled.
                    if (!locale.startsWith("en_", ignoreCase = true) && !locale.equals("en", ignoreCase = true)) continue
                    val speaker = item.optString("name").ifBlank { id.substringAfter("-").substringBeforeLast("-") }
                    val quality = item.optString("quality")
                    result.add(VoicePresetOption(id, "$locale · $speaker ($quality)"))
                }
                result.distinctBy { it.id }.sortedBy { it.id }
            }
        }.getOrElse { emptyList() }
    }

    suspend fun fetchPhononVoiceCatalog(): List<VoicePresetOption> = withContext(Dispatchers.IO) {
        runCatching {
            val cacheFile = safeChild("shared/phonon-voices.jsonl")
            val raw = if (cacheFile.isFile && cacheFile.length() > 1_000L) {
                cacheFile.readText(Charsets.UTF_8)
            } else {
                val url = "https://huggingface.co/gradium/phonon-voices/resolve/main/voices.jsonl"
                val request = Request.Builder().url(url).header("User-Agent", "JARVIS-Android-TTS/1.0").get().build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) error("Phonon voice catalogue HTTP ${response.code}")
                    response.body?.string().orEmpty().also { body ->
                        require(body.isNotBlank()) { "Phonon voice catalogue response was empty." }
                        cacheFile.parentFile?.mkdirs()
                        cacheFile.writeText(body, Charsets.UTF_8)
                    }
                }
            }
            val parsed = parsePhononVoiceCatalog(raw)
            cachedPhononVoiceIds = parsed.second
            parsed.first
        }.getOrElse { emptyList() }
    }

    fun isKnownPhononVoice(voice: String): Boolean {
        val key = voice.trim().lowercase(Locale.US)
        return key == "default" || key in PHONON_VOICE_IDS || key in phononVoiceMap()
    }

    private fun phononVoiceMap(): Map<String, String> {
        cachedPhononVoiceIds?.let { return it }
        return synchronized(this) {
            cachedPhononVoiceIds ?: runCatching {
                val file = safeChild("shared/phonon-voices.jsonl")
                if (file.isFile && file.length() > 1_000L) parsePhononVoiceCatalog(file.readText(Charsets.UTF_8)).second
                else emptyMap()
            }.getOrDefault(emptyMap()).also { cachedPhononVoiceIds = it }
        }
    }

    private fun parsePhononVoiceCatalog(raw: String): Pair<List<VoicePresetOption>, Map<String, String>> {
        val ids = linkedMapOf<String, String>()
        val options = mutableListOf<VoicePresetOption>()
        raw.lineSequence().forEach { line ->
            val entry = runCatching { JSONObject(line) }.getOrNull() ?: return@forEach
            val voiceId = entry.optString("voice_id").ifBlank {
                entry.optString("id").ifBlank {
                    entry.optString("file").substringAfterLast('/').substringBeforeLast('.')
                }
            }.trim()
            if (voiceId.isBlank()) return@forEach
            val language = entry.optString("language").trim().lowercase(Locale.US)
            val locale = entry.optString("locale").trim().lowercase(Locale.US)
            val isEnglish = language.startsWith("en") || locale.startsWith("en")
            if (!isEnglish) return@forEach

            val name = entry.optString("name").ifBlank { voiceId }
            val legacyKey = PHONON_VOICE_IDS.entries.firstOrNull { it.value == voiceId }?.key
            val key = legacyKey ?: "phonon_" + voiceId.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "_")
            ids[key] = voiceId
            val localeLabel = entry.optString("locale").ifBlank { "English" }
            options.add(VoicePresetOption(key, "$name · $localeLabel"))
        }
        val all = (listOf(VoicePresetOption("default", "Default (bundled)")) + options)
            .distinctBy { it.id }
            .sortedWith(compareBy<VoicePresetOption> { it.id != "default" }.thenBy { it.label })
        return all to ids
    }

    /**
     * Downloads only the voice-index archives needed to enumerate every selectable voice.
     * The full acoustic models remain opt-in and are downloaded only for the chosen provider.
     */
    suspend fun ensureVoiceCatalogAssets() = withContext(Dispatchers.IO) {
        val catalogAssets = listOf(
            AssetSpec(
                relativePath = "kitten/voices_en.npz",
                url = "$KITTEN_HF_BASE/voices_en.npz",
                minBytes = 100_000L,
                label = "KittenTTS Pico voice index"
            ),
            AssetSpec(
                relativePath = "kokoro/voices-v1.0.bin",
                url = "$KOKORO_RELEASE_BASE/voices-v1.0.bin",
                minBytes = 10_000_000L,
                label = "Kokoro v1.0 voice index"
            ),
            AssetSpec(
                relativePath = "kokoro/voices-v1.1-zh.bin",
                url = "$KOKORO_RELEASE_BASE/voices-v1.1-zh.bin",
                minBytes = 25_000_000L,
                label = "Kokoro v1.1 voice index"
            )
        )
        catalogAssets.forEach { spec ->
            val destination = safeChild(spec.relativePath)
            if (destination.isFile && destination.length() >= spec.minBytes) return@forEach
            destination.parentFile?.mkdirs()
            val temporary = File(destination.parentFile, destination.name + ".part")
            try {
                downloadFile(spec.url, temporary) { _, _ -> }
                require(temporary.length() >= spec.minBytes) {
                    "Downloaded ${spec.label} was incomplete (${temporary.length()} bytes)."
                }
                if (destination.exists()) destination.delete()
                if (!temporary.renameTo(destination)) {
                    temporary.copyTo(destination, overwrite = true)
                }
            } finally {
                if (temporary.exists()) temporary.delete()
            }
        }
    }

    fun isPackInstalled(provider: TtsProvider, voiceHint: String = ""): Boolean {
        val assets = requiredAssets(provider, voiceHint)
        if (assets.isEmpty()) return true
        return assets.all { spec ->
            val f = safeChild(spec.relativePath)
            f.isFile && f.length() >= spec.minBytes
        }
    }

    fun installedSizeMb(provider: TtsProvider, voiceHint: String = ""): Float {
        val assets = requiredAssets(provider, voiceHint)
        var bytes = 0L
        assets.forEach { spec ->
            val f = safeChild(spec.relativePath)
            if (f.isFile) bytes += f.length()
        }
        return bytes / (1024f * 1024f)
    }

    fun allPackStatuses(sherpaVoice: String, piperVoice: String, kokoroVoice: String = "am_eric", phononVoice: String = "edwin"): Map<TtsProvider, TtsPackStatus> =
        TtsProvider.entries.associateWith { p ->
            val hint = when (p) {
                TtsProvider.SHERPA, TtsProvider.SAY -> sherpaVoice
                TtsProvider.PIPER -> piperVoice
                TtsProvider.PHONON -> phononVoice
                TtsProvider.KOKORO -> kokoroVoice
                else -> ""
            }
            val ok = isPackInstalled(p, hint)
            TtsPackStatus(
                provider = p,
                installed = ok,
                sizeMb = if (ok) installedSizeMb(p, hint) else 0f
            )
        }

    suspend fun ensurePackDownloaded(
        provider: TtsProvider,
        voiceHint: String = "",
        onProgress: (TtsDownloadProgress) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val assets = requiredAssets(provider, voiceHint)
        if (assets.isEmpty()) return@withContext Result.success(Unit)

        runCatching {
            val totalFiles = assets.size
            assets.forEachIndexed { index, spec ->
                val dest = safeChild(spec.relativePath)
                if (dest.isFile && dest.length() >= spec.minBytes) {
                    onProgress(
                        TtsDownloadProgress(
                            provider = provider,
                            fraction = (index + 1f) / totalFiles,
                            detail = "${spec.label} ready"
                        )
                    )
                    return@forEachIndexed
                }

                dest.parentFile?.mkdirs()
                val tmp = File(dest.parentFile, "${dest.name}.part")
                try {
                    downloadFile(spec.url, tmp) { fileFrac, mbSoFar ->
                        val overall = (index + fileFrac) / totalFiles
                        onProgress(
                            TtsDownloadProgress(
                                provider = provider,
                                fraction = overall.coerceIn(0f, 1f),
                                detail = "Downloading ${spec.label} (${"%.1f".format(mbSoFar)} MB)…"
                            )
                        )
                    }
                    if (tmp.length() < spec.minBytes) {
                        error("Downloaded ${spec.label} was too small (${tmp.length()} bytes).")
                    }
                    if (dest.exists()) dest.delete()
                    if (!tmp.renameTo(dest)) {
                        tmp.copyTo(dest, overwrite = true)
                        tmp.delete()
                    }
                } finally {
                    if (tmp.exists()) tmp.delete()
                }
            }
            onProgress(
                TtsDownloadProgress(
                    provider = provider,
                    fraction = 1f,
                    detail = "${provider.displayName} ready offline"
                )
            )
        }
    }

    fun deletePack(provider: TtsProvider) {
        val dirName = when (provider) {
            TtsProvider.KITTEN -> "kitten"
            TtsProvider.KOKORO -> "kokoro"
            TtsProvider.SHERPA, TtsProvider.PIPER, TtsProvider.SAY -> "piper"
            TtsProvider.PHONON -> "phonon"
            else -> return
        }
        val dir = safeChild(dirName)
        if (dir.exists()) {
            dir.deleteRecursively()
        }
    }

    private fun requiredAssets(provider: TtsProvider, voiceHint: String): List<AssetSpec> {
        val sharedG2p = AssetSpec(
            relativePath = "shared/cmu_misaki_us.json",
            url = "$KITTEN_HF_BASE/g2p/cmu_misaki_us.json",
            minBytes = 500_000L,
            label = "English G2P Lexicon"
        )

        return when (provider) {
            TtsProvider.EDGE_NEURAL,
            TtsProvider.ANDROID_NEURAL -> emptyList()

            TtsProvider.PHONON -> {
                val voice = voiceHint.trim().lowercase(Locale.US).ifBlank { "edwin" }
                val common = listOf(
                    AssetSpec("phonon/config.json", "$PHONON_MODEL_BASE/config.json", 100L, "Phonon model config"),
                    AssetSpec("phonon/tokenizer.json", "$PHONON_MODEL_BASE/tokenizer.json", 100L, "Phonon tokenizer"),
                    AssetSpec("phonon/default-voice.safetensors", "$PHONON_MODEL_BASE/default-voice.safetensors", 1_000L, "Phonon default voice"),
                    AssetSpec("phonon/model.q8.gguf", "$PHONON_MODEL_BASE/model.q8.gguf", 50_000_000L, "Phonon 31M Q8 model")
                )
                if (voice == "default") common else {
                    val voiceId = PHONON_VOICE_IDS[voice] ?: phononVoiceMap()[voice]
                        ?: error("Unsupported Phonon voice: $voice")
                    common + AssetSpec("phonon/voices/$voice.safetensors", "$PHONON_VOICE_BASE/$voiceId.safetensors", 1_000L, "Phonon $voice voice")
                }
            }

            TtsProvider.KITTEN -> listOf(
                sharedG2p,
                AssetSpec(
                    relativePath = "kitten/vocab.json",
                    url = "$KITTEN_HF_BASE/vocab.json",
                    minBytes = 500L,
                    label = "Kitten Vocab"
                ),
                AssetSpec(
                    relativePath = "kitten/voices_en.npz",
                    url = "$KITTEN_HF_BASE/voices_en.npz",
                    minBytes = 100_000L,
                    label = "Kitten English Voices"
                ),
                AssetSpec(
                    relativePath = "kitten/kitten_tts_2_pico_en.onnx",
                    url = "$KITTEN_HF_BASE/kitten_tts_2_pico_en.onnx",
                    minBytes = 3_000_000L,
                    label = "KittenTTS 2 Pico ONNX"
                )
            )

            TtsProvider.KOKORO -> {
                val voice = voiceHint.trim().ifBlank { "am_eric" }
                val modelName = if (usesKokoroV11Model(voice)) "kokoro-v1.1-zh.int8.onnx" else "kokoro-v1.0.int8.onnx"
                val modelMin = if (modelName == "kokoro-v1.1-zh.int8.onnx") 100_000_000L else 50_000_000L
                listOf(
                    sharedG2p,
                    AssetSpec(
                        relativePath = "kokoro/voices-v1.0.bin",
                        url = "$KOKORO_RELEASE_BASE/voices-v1.0.bin",
                        minBytes = 10_000_000L,
                        label = "Kokoro v1.0 54-voice archive"
                    ),
                    AssetSpec(
                        relativePath = "kokoro/voices-v1.1-zh.bin",
                        url = "$KOKORO_RELEASE_BASE/voices-v1.1-zh.bin",
                        minBytes = 25_000_000L,
                        label = "Kokoro v1.1-zh 103-voice archive"
                    ),
                    AssetSpec(
                        relativePath = "kokoro/$modelName",
                        url = "$KOKORO_RELEASE_BASE/$modelName",
                        minBytes = modelMin,
                        label = "Kokoro-82M $modelName"
                    )
                )
            }

            TtsProvider.SHERPA, TtsProvider.SAY -> {
                val (voiceKey, remotePath) = if (voiceHint.equals("bryce", ignoreCase = true)) {
                    "en_US-bryce-medium" to "en/en_US/bryce/medium"
                } else {
                    "en_GB-alan-medium" to "en/en_GB/alan/medium"
                }
                listOf(
                    sharedG2p,
                    AssetSpec(
                        relativePath = "piper/$voiceKey.onnx.json",
                        url = "$PIPER_HF_BASE/$remotePath/$voiceKey.onnx.json",
                        minBytes = 500L,
                        label = "$voiceKey config"
                    ),
                    AssetSpec(
                        relativePath = "piper/$voiceKey.onnx",
                        url = "$PIPER_HF_BASE/$remotePath/$voiceKey.onnx",
                        minBytes = 20_000_000L,
                        label = "$voiceKey ONNX"
                    )
                )
            }

            TtsProvider.PIPER -> {
                val voiceKey = voiceHint.trim().ifBlank { "en_GB-alan-medium" }
                require(Regex("^[A-Za-z]{2,3}_[A-Za-z]{2,3}-[A-Za-z0-9_]+-(low|medium|high|x_low)$").matches(voiceKey)) {
                    "Unsupported Piper voice ID: $voiceKey"
                }
                val locale = voiceKey.substringBefore("-")
                val speaker = voiceKey.substringAfter("-").substringBeforeLast("-")
                val quality = voiceKey.substringAfterLast("-")
                val remotePath = "${locale.substringBefore("_")}/$locale/$speaker/$quality"
                listOf(
                    sharedG2p,
                    AssetSpec(
                        relativePath = "piper/$voiceKey.onnx.json",
                        url = "$PIPER_HF_BASE/$remotePath/$voiceKey.onnx.json",
                        minBytes = 500L,
                        label = "$voiceKey config"
                    ),
                    AssetSpec(
                        relativePath = "piper/$voiceKey.onnx",
                        url = "$PIPER_HF_BASE/$remotePath/$voiceKey.onnx",
                        minBytes = 1_000_000L,
                        label = "$voiceKey ONNX"
                    )
                )
            }
        }
    }

    private fun downloadFile(
        url: String,
        target: File,
        onProgress: (Float, Float) -> Unit
    ) {
        require(url.startsWith("https://")) { "Model downloads must use HTTPS." }
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "JARVIS-Android-TTS/1.0")
            .get()
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                error("Download failed (HTTP ${resp.code})")
            }
            val body = resp.body ?: error("Empty download response")
            val total = body.contentLength()
            val buf = ByteArray(64 * 1024)
            var downloaded = 0L
            var lastEmit = 0L

            body.byteStream().use { input ->
                FileOutputStream(target).use { out ->
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 180L) {
                            lastEmit = now
                            val frac = if (total > 0) (downloaded.toFloat() / total.toFloat()) else 0.5f
                            onProgress(frac.coerceIn(0f, 0.99f), downloaded / (1024f * 1024f))
                        }
                    }
                }
            }
            onProgress(1f, downloaded / (1024f * 1024f))
        }
    }

    private fun safeChild(relativePath: String): File {
        val candidate = File(rootDir, relativePath).canonicalFile
        val rootCanonical = rootDir.canonicalPath
        require(candidate.path == rootCanonical || candidate.path.startsWith(rootCanonical + File.separator)) {
            "Invalid model path"
        }
        return candidate
    }

    private fun sanitizeVoiceId(voiceId: String): String =
        voiceId.replace(Regex("[^A-Za-z0-9_\\-]"), "").ifBlank { "en_GB-alan-medium" }

    companion object {
        private const val KITTEN_HF_BASE = "https://huggingface.co/KittenML/kitten-tts-2-pico/resolve/main"
        private const val KOKORO_RELEASE_BASE = "https://github.com/thewh1teagle/kokoro-onnx/releases/download/model-files-v1.1"
        private const val PIPER_HF_BASE = "https://huggingface.co/rhasspy/piper-voices/resolve/v1.0.0"
        private const val PHONON_MODEL_BASE = "https://huggingface.co/gradium/phonon-31m-en/resolve/main"
        private const val PHONON_VOICE_BASE = "https://huggingface.co/gradium/phonon-voices/resolve/main/voices"
        private val PHONON_VOICE_IDS = mapOf(
            "edwin" to "zUCxzrOrugTSis03",
            "toby" to "dME3IWyZBvmh1n1q",
            "aldric" to "gSgG5Tor0GPEnqzC",
            "trevor" to "0zLApsZfVLLNaEGl",
            "hugh" to "YyKcxPG7iIgS3jsK",
            "spencer" to "JOW0vchyswkQUMDS",
            "bramwell" to "y2eiKxtQo2B67deU"
        )
    }
}
