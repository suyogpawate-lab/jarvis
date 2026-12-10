package com.example.voice

import android.content.Context
import com.example.model.TtsProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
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

    fun kokoroAllVoiceNames(): List<String> =
        (NpzVoiceReader.listVoiceNames(kokoroV1VoicesFile()) +
            NpzVoiceReader.listVoiceNames(kokoroV11VoicesFile())).distinct().sorted()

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
            val result = linkedMapOf<String, VoicePresetOption>()
            var nextUrl: String? = "https://huggingface.co/api/models/rhasspy/piper-voices/tree/v1.0.0/en?recursive=true&expand=false&limit=1000"
            var pages = 0
            while (!nextUrl.isNullOrBlank() && pages++ < 20) {
                val url = nextUrl!!
                require(url.startsWith("https://huggingface.co/")) { "Unexpected Piper catalogue URL." }
                val request = Request.Builder().url(url).header("User-Agent", "JARVIS-Android-TTS/1.0").get().build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) error("Piper voice catalogue HTTP ${response.code}")
                    val entries = JSONArray(response.body?.string().orEmpty())
                    for (i in 0 until entries.length()) {
                        val item = entries.optJSONObject(i) ?: continue
                        val remotePath = item.optString("path")
                        if (!remotePath.endsWith(".onnx") || remotePath.endsWith(".onnx.json")) continue
                        val id = remotePath.substringAfterLast("/").removeSuffix(".onnx")
                        if (!Regex("^[A-Za-z]{2,3}_[A-Za-z]{2,3}-[A-Za-z0-9_]+-(low|medium|high|x_low)$").matches(id)) continue
                        val locale = id.substringBefore("-")
                        val speaker = id.substringAfter("-").substringBeforeLast("-").replace('_', ' ')
                        val quality = id.substringAfterLast("-")
                        result[id] = VoicePresetOption(id, "$locale · $speaker ($quality)")
                    }
                    nextUrl = response.header("Link")?.split(",")?.firstOrNull { it.contains("rel=\"next\"") }
                        ?.let { Regex("<([^>]+)>").find(it)?.groupValues?.get(1) }
                }
            }
            result.values.sortedBy { it.id }
        }.getOrElse { emptyList() }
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

    fun allPackStatuses(sherpaVoice: String, piperVoice: String): Map<TtsProvider, TtsPackStatus> =
        TtsProvider.entries.associateWith { p ->
            val hint = when (p) {
                TtsProvider.SHERPA, TtsProvider.SAY -> sherpaVoice
                TtsProvider.PIPER -> piperVoice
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
            TtsProvider.PHONON,
            TtsProvider.ANDROID_NEURAL -> emptyList()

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
                val voicePackName = if (voice.startsWith("zf_") || voice.startsWith("zm_") ||
                    voice in setOf("af_maple", "af_sol", "bf_vale")) "voices-v1.1-zh.bin" else "voices-v1.0.bin"
                val voicePackMin = if (voicePackName == "voices-v1.1-zh.bin") 25_000_000L else 10_000_000L
                val modelMin = if (modelName == "kokoro-v1.1-zh.int8.onnx") 100_000_000L else 50_000_000L
                val voiceUrl = "$KOKORO_RELEASE_BASE/$voicePackName"
                val modelUrl = "$KOKORO_RELEASE_BASE/$modelName"
                listOf(
                    sharedG2p,
                    AssetSpec(
                        relativePath = "kokoro/$voicePackName",
                        url = voiceUrl,
                        minBytes = voicePackMin,
                        label = if (voicePackName == "voices-v1.1-zh.bin") "Kokoro v1.1-zh voice archive" else "Kokoro v1.0 voice archive"
                    ),
                    AssetSpec(
                        relativePath = "kokoro/$modelName",
                        url = modelUrl,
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
    }
}
