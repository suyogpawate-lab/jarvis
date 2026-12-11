package com.example.voice

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import com.example.model.TtsProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

data class VoicePresetOption(
    val id: String,
    val label: String
)

/**
 * 100% standalone native Android neural TTS inference engine running directly on CPU via
 * ONNX Runtime (`com.microsoft.onnxruntime:onnxruntime-android`) + Android `AudioTrack` PCM.
 *
 * Implements all local neural engines from `suyogpawate-lab/jarvis` WITHOUT Termux or Python:
 *  - KittenTTS 2 Pico ONNX (24kHz: `otis_en`, `eleanor_en`, `edith_en`, `frank_en`)
 *  - Kokoro-82M INT8 ONNX (24kHz: `am_eric`, `bm_george`, `bm_daniel`, `bm_lewis`, `jarvis_whisper`, …)
 *  - Sherpa Dual-Voice VITS ONNX (22.05kHz: `alan` UK / `bryce` US)
 *  - Piper VITS Neural ONNX (22.05kHz: `en_GB-alan-medium`, `northern_english_male`, `cori`)
 *  - ZIP-Say Chunked VITS Pipeline (exact 50-word first chunk -> 15-word sentence chunks)
 *  - Phonon 31M local ARM64 worker with the full downloadable English voice catalogue
 */
private data class KittenAudioChunk(val tokens: List<Long>, val pauseAfterMs: Int)

class OnnxNeuralTtsEngine(
    private val modelManager: TtsModelManager
) {
    private val phonemizer = EnglishIpaPhonemizer()
    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

    private val sessionLock = Any()
    private var cachedModelPath: String? = null
    private var cachedSession: OrtSession? = null

    private val voiceLock = Any()
    private var cachedVoiceKey: String? = null
    private var cachedVoiceTable: NpzVoiceReader.VoiceStyleTable? = null

    private val generation = AtomicInteger(0)
    private val piperWarmupLock = Any()
    private val warmedPiperKeys = mutableSetOf<String>()
    private val warmedKokoroKeys = mutableSetOf<String>()
    private val kittenWarmupMutex = Mutex()
    private val warmedKittenKeys = mutableSetOf<String>()

    @Volatile
    private var activeTrack: AudioTrack? = null
    @Volatile private var playbackSpeed: Float = 1.0f
    @Volatile private var playbackPitch: Float = 1.0f

    fun setPlaybackParameters(speed: Float, pitch: Float) {
        playbackSpeed = speed.coerceIn(0.6f, 1.6f)
        playbackPitch = pitch.coerceIn(0.6f, 1.6f)
    }


    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    fun interrupt() {
        generation.incrementAndGet()
        val track = activeTrack
        activeTrack = null
        runCatching {
            track?.pause()
            track?.flush()
            track?.stop()
            track?.release()
        }
    }

    fun release() {
        interrupt()
        synchronized(sessionLock) {
            runCatching { cachedSession?.close() }
            cachedSession = null
            cachedModelPath = null
        }
        synchronized(voiceLock) {
            cachedVoiceTable = null
            cachedVoiceKey = null
        }
        synchronized(piperWarmupLock) { warmedPiperKeys.clear() }
        synchronized(voiceLock) { warmedKokoroKeys.clear() }
        kittenWarmupMutex.tryLock().let { locked ->
            if (locked) {
                warmedKittenKeys.clear()
                kittenWarmupMutex.unlock()
            }
        }
    }

    suspend fun prewarmKitten(voiceId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            kittenWarmupMutex.withLock {
                val modelFile = modelManager.kittenModelFile()
                val voicesFile = modelManager.kittenVoicesFile()
                val vocabFile = modelManager.kittenVocabFile()
                val g2pFile = modelManager.sharedG2pLexiconFile()
                require(modelFile.isFile && voicesFile.isFile && vocabFile.isFile) {
                    "KittenTTS Pico ONNX pack is not downloaded yet."
                }
                val voiceName = voiceId.trim().lowercase(Locale.US).substringBefore("_").ifBlank { "otis" }
                val key = "${modelFile.absolutePath}:$voiceName"
                if (key in warmedKittenKeys) return@withLock
                val vocab = loadVocabJson(vocabFile)
                val styleTable = getOrLoadVoice(voicesFile, voiceName)
                val session = getOrLoadSession(modelFile)
                val warmupTokens = buildKittenTokenChunks("Hello.", vocab, g2pFile, maxTokens = 500).firstOrNull()?.tokens
                if (!warmupTokens.isNullOrEmpty()) {
                    inferStyleTts2(session, warmupTokens, styleTable, 0.88f)
                }
                warmedKittenKeys.add(key)
            }
        }
    }

    suspend fun prewarmKokoro(voiceId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val modelFile = modelManager.kokoroModelFile(voiceId)
            val voicesFile = modelManager.kokoroVoicesFile(voiceId)
            val g2pFile = modelManager.sharedG2pLexiconFile()
            require(modelFile.isFile && voicesFile.isFile && g2pFile.isFile) {
                "Kokoro ONNX pack is not downloaded yet."
            }
            val actualVoice = if (voiceId.equals("jarvis_whisper", ignoreCase = true)) "am_eric"
                else voiceId.trim().ifBlank { "am_eric" }
            val key = "${modelFile.absolutePath}:$actualVoice"
            synchronized(voiceLock) {
                if (key !in warmedKokoroKeys) {
                    val session = getOrLoadSession(modelFile)
                    val metaVocab = session.metadata.customMetadata["kokoro_config"]
                    val vocab = if (!metaVocab.isNullOrBlank()) {
                        parseVocabObject(JSONObject(metaVocab).getJSONObject("vocab"))
                    } else {
                        loadVocabJson(modelManager.kittenVocabFile())
                    }
                    val styleTable = getOrLoadVoice(voicesFile, actualVoice)
                    val ipa = phonemizer.toMisakiIpa("JARVIS is ready.", g2pFile)
                    val tokens = encodeIpaTokens(ipa, vocab, maxTokens = 480)
                    require(tokens.isNotEmpty()) { "Kokoro warm-up produced no phoneme tokens." }
                    val pcm = inferStyleTts2(session, tokens, styleTable, 1.0f)
                    require(pcm.isNotEmpty()) { "Kokoro warm-up inference returned no audio." }
                    warmedKokoroKeys.add(key)
                }
            }
        }
    }

    suspend fun speakKitten(
        text: String,
        voiceId: String,
        speed: Float = 0.88f,
        onPlaybackStarted: () -> Unit,
        onPlaybackFinished: () -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val myGen = generation.incrementAndGet()
        runCatching {
            val modelFile = modelManager.kittenModelFile()
            val voicesFile = modelManager.kittenVoicesFile()
            val vocabFile = modelManager.kittenVocabFile()
            val g2pFile = modelManager.sharedG2pLexiconFile()
            require(modelFile.isFile && voicesFile.isFile && vocabFile.isFile) {
                "KittenTTS Pico ONNX pack is not downloaded yet."
            }

            val vocab = loadVocabJson(vocabFile)
            val voiceName = voiceId.trim().lowercase(Locale.US).substringBefore("_").ifBlank { "otis" }
            val styleTable = getOrLoadVoice(voicesFile, voiceName)
            val session = getOrLoadSession(modelFile)

            // Mirror the CLI's 500-phoneme safety window. Build complete word-aware
            // chunks instead of truncating a long phoneme sequence at an arbitrary index.
            val tokenChunks = buildKittenTokenChunks(text, vocab, g2pFile, maxTokens = 500)
            var started = false
            val audioQueue = Channel<Triple<Int, FloatArray, Int>>(capacity = 1)
            try {
                coroutineScope {
                    val producer = launch(Dispatchers.Default) {
                        try {
                            for ((idx, chunk) in tokenChunks.withIndex()) {
                                if (generation.get() != myGen) break
                                if (chunk.tokens.isEmpty()) continue
                                val pcm = inferStyleTts2(session, chunk.tokens, styleTable, speed.coerceIn(0.6f, 1.6f))
                                if (pcm.isNotEmpty() && generation.get() == myGen) {
                                    audioQueue.send(Triple(idx, pcm, chunk.pauseAfterMs))
                                }
                            }
                        } finally {
                            audioQueue.close()
                        }
                    }
                    try {
                        for ((idx, pcm, pauseAfterMs) in audioQueue) {
                            if (generation.get() != myGen) break
                            if (!started) {
                                started = true
                                onPlaybackStarted()
                            }
                            playPcmBlocking(pcm, sampleRate = 24_000, myGen = myGen)
                            if (idx < tokenChunks.lastIndex && generation.get() == myGen) {
                                playSilenceBlocking(durationMs = pauseAfterMs, sampleRate = 24_000, myGen = myGen)
                            }
                        }
                    } finally {
                        if (generation.get() != myGen) {
                            audioQueue.cancel()
                            producer.cancel()
                        }
                    }
                }
            } finally {
                audioQueue.cancel()
                if (started) onPlaybackFinished()
            }
        }
    }

    suspend fun speakKokoro(
        text: String,
        voiceId: String,
        speed: Float = 1.0f,
        onPlaybackStarted: () -> Unit,
        onPlaybackFinished: () -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val myGen = generation.incrementAndGet()
        runCatching {
            val modelFile = modelManager.kokoroModelFile(voiceId)
            val voicesFile = modelManager.kokoroVoicesFile(voiceId)
            val g2pFile = modelManager.sharedG2pLexiconFile()
            require(modelFile.isFile && voicesFile.isFile) {
                "Kokoro-82M ONNX pack is not downloaded yet."
            }

            val session = getOrLoadSession(modelFile)
            val metaVocab = session.metadata.customMetadata["kokoro_config"]
            val vocab = if (!metaVocab.isNullOrBlank()) {
                parseVocabObject(JSONObject(metaVocab).getJSONObject("vocab"))
            } else if (modelManager.kittenVocabFile().isFile) {
                loadVocabJson(modelManager.kittenVocabFile())
            } else {
                error("Kokoro ONNX model is missing embedded kokoro_config vocab.")
            }

            val isWhisper = voiceId.equals("jarvis_whisper", ignoreCase = true)
            val actualVoice = if (isWhisper) "am_eric" else voiceId.trim().ifBlank { "am_eric" }
            val styleTable = getOrLoadVoice(voicesFile, actualVoice)

            val chunks = splitSentences(text, maxWords = 28)
            var started = false
            try {
                for ((idx, chunk) in chunks.withIndex()) {
                    if (generation.get() != myGen) break
                    val ipa = phonemizer.toMisakiIpa(chunk, g2pFile)
                    val tokens = encodeIpaTokens(ipa, vocab, maxTokens = 480)
                    if (tokens.isEmpty()) continue

                    var audio = inferStyleTts2(session, tokens, styleTable, speed.coerceIn(0.6f, 1.6f))
                    if (isWhisper && audio.isNotEmpty()) {
                        audio = applyWhisperTexture(audio)
                    }
                    if (audio.isEmpty() || generation.get() != myGen) continue
                    if (!started) {
                        started = true
                        onPlaybackStarted()
                    }
                    playPcmBlocking(audio, sampleRate = 24_000, myGen = myGen)
                    if (idx < chunks.lastIndex && generation.get() == myGen) {
                        playSilenceBlocking(durationMs = 170, sampleRate = 24_000, myGen = myGen)
                    }
                }
            } finally {
                if (started) onPlaybackFinished()
            }
        }
    }

    suspend fun speakPiperOrSherpa(
        text: String,
        provider: TtsProvider,
        voiceId: String,
        chunkedZipSay: Boolean = false,
        onPlaybackStarted: () -> Unit,
        onPlaybackFinished: () -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val myGen = generation.incrementAndGet()
        runCatching {
            val resolvedVoiceKey = resolvePiperVoiceKey(provider, voiceId)
            val modelFile = modelManager.piperModelFile(resolvedVoiceKey)
            val configFile = modelManager.piperConfigFile(resolvedVoiceKey)
            val g2pFile = modelManager.sharedG2pLexiconFile()
            require(modelFile.isFile && configFile.isFile) {
                "${provider.displayName} ONNX pack ($resolvedVoiceKey) is not downloaded yet."
            }

            val cfg = JSONObject(configFile.readText(Charsets.UTF_8))
            val sampleRate = cfg.optJSONObject("audio")?.optInt("sample_rate", 22050) ?: 22050
            val inf = cfg.optJSONObject("inference")

            // Exact Sherpa / Piper tuning parameters from voice/sherpa_tts.py & piper_tts.py
            val noiseScale: Float
            val lengthScale: Float
            val noiseW: Float
            if (provider == TtsProvider.SHERPA && voiceId.equals("bryce", ignoreCase = true)) {
                noiseScale = 0.70f
                lengthScale = 0.95f
                noiseW = 0.85f
            } else if (provider == TtsProvider.SHERPA || provider == TtsProvider.SAY) {
                noiseScale = 0.667f
                lengthScale = 0.92f
                noiseW = 0.80f
            } else {
                noiseScale = inf?.optDouble("noise_scale", 0.667)?.toFloat() ?: 0.667f
                lengthScale = inf?.optDouble("length_scale", 1.0)?.toFloat() ?: 1.0f
                noiseW = inf?.optDouble("noise_w", 0.8)?.toFloat() ?: 0.8f
            }

            val idMapObj = cfg.getJSONObject("phoneme_id_map")
            val phonemeMap = HashMap<String, List<Long>>(idMapObj.length())
            val keys = idMapObj.keys()
            while (keys.hasNext()) {
                val sym = keys.next()
                val arr = idMapObj.getJSONArray(sym)
                val ids = ArrayList<Long>(arr.length())
                for (i in 0 until arr.length()) ids.add(arr.getLong(i))
                phonemeMap[sym] = ids
            }

            val session = getOrLoadSession(modelFile)
            val chunks = if (chunkedZipSay) {
                phononChunkText(text)
            } else {
                splitSentences(text, maxWords = 26)
            }

            var started = false
            try {
                for ((idx, chunk) in chunks.withIndex()) {
                    if (generation.get() != myGen) break
                    // Piper VITS treats a terminal full stop as a long prosodic silence on some
                    // voices. Keep sentence boundaries in the chunker, but replace that model-
                    // generated tail with a controlled 300 ms inter-sentence pause.
                    val piperSentenceEnd = provider == TtsProvider.PIPER && chunk.trimEnd().endsWith(".")
                    val speechChunk = if (provider == TtsProvider.PIPER) {
                        chunk.trimEnd().replace(Regex("[.!?…]+$"), "").trimEnd()
                    } else {
                        chunk
                    }
                    val ipa = phonemizer.toPiperIpa(speechChunk, g2pFile)
                    val ids = encodePiperIds(ipa, phonemeMap)
                    if (ids.size <= 2) continue

                    val pcm = inferPiperVits(session, ids, noiseScale, lengthScale, noiseW)
                    if (pcm.isEmpty() || generation.get() != myGen) continue
                    if (!started) {
                        started = true
                        onPlaybackStarted()
                    }
                    playPcmBlocking(pcm, sampleRate = sampleRate, myGen = myGen)
                    if (idx < chunks.lastIndex && generation.get() == myGen) {
                        val pauseMs = if (piperSentenceEnd) 200 else 100
                        playSilenceBlocking(durationMs = pauseMs, sampleRate = sampleRate, myGen = myGen)
                    }
                }
            } finally {
                if (started) onPlaybackFinished()
            }
        }
    }

    /**
     * Connects to a Phonon 31M HTTP server (local or LAN, NO Termux required)
     * matching `voice/phonon_tts.py` voices (`edwin`, `toby`, `aldric`, `trevor`, `hugh`, `spencer`, `bramwell`).
     */
    suspend fun prewarmPhonon(baseUrl: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanBase = validateHttpUrl(baseUrl.ifBlank { "http://127.0.0.1:21342" })
            val request = Request.Builder().url("$cleanBase/health").get().build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("Phonon health check HTTP ${response.code}")
                val payload = JSONObject(response.body?.string().orEmpty())
                require(payload.optBoolean("ready", payload.optBoolean("ok", false))) {
                    payload.optString("error").ifBlank { "Phonon service is reachable but its model is not warmed." }
                }
            }
        }
    }

    suspend fun speakPhononHttp(
        text: String,
        baseUrl: String,
        voice: String,
        onPlaybackStarted: () -> Unit,
        onPlaybackFinished: () -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val myGen = generation.incrementAndGet()
        runCatching {
            val cleanBase = validateHttpUrl(baseUrl.ifBlank { "http://127.0.0.1:21342" })
            val selectedVoice = voice.trim().lowercase(Locale.US).ifBlank { "edwin" }
            val bodyJson = JSONObject()
                .put("text", text)
                .put("voice", selectedVoice)
                .toString()

            val req = Request.Builder()
                .url("$cleanBase/synthesize")
                .header("Content-Type", "application/json")
                .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            val wavBytes: ByteArray = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("Phonon server HTTP ${resp.code} at $cleanBase")
                }
                val contentType = resp.header("Content-Type").orEmpty().lowercase(Locale.US)
                val raw = resp.body?.bytes() ?: error("Empty Phonon response")
                if (contentType.contains("audio/") || (raw.size >= 4 && String(raw, 0, 4) == "RIFF")) {
                    raw
                } else {
                    val json = JSONObject(String(raw, Charsets.UTF_8))
                    val path = json.optString("path", "").trim()
                    val wavFile = File(path)
                    if (path.isNotEmpty() && wavFile.isFile) {
                        wavFile.readBytes()
                    } else {
                        error(json.optString("error", "Phonon returned no audio payload."))
                    }
                }
            }

            if (generation.get() != myGen) return@runCatching
            val (pcm, sampleRate) = decodePcm16Wav(wavBytes)
            if (pcm.isEmpty()) error("Phonon WAV audio was empty.")
            onPlaybackStarted()
            try {
                playPcmBlocking(pcm, sampleRate = sampleRate, myGen = myGen)
            } finally {
                onPlaybackFinished()
            }
        }
    }

    /**
     * Sentence-aware Kitten chunking with a hard 500-phoneme ceiling. A long
     * sentence is split only between words; no encoded audio is silently cut.
     */
    private fun buildKittenTokenChunks(
        text: String,
        vocab: Map<String, Long>,
        g2pFile: File,
        maxTokens: Int
    ): List<KittenAudioChunk> {
        val result = ArrayList<KittenAudioChunk>()
        val sentences = splitSentences(text, maxWords = 1_000_000)
        for (sentence in sentences) {
            val trimmedSentence = sentence.trim()
            val sentencePause = if (
                trimmedSentence.endsWith(".") || trimmedSentence.endsWith("!") || trimmedSentence.endsWith("?")
            ) 300 else 200
            val words = sentence.split(Regex("\\s+")).filter { it.isNotBlank() }
            var currentText = ""
            var currentTokens = emptyList<Long>()
            for (word in words) {
                val candidate = if (currentText.isEmpty()) word else "$currentText $word"
                val candidateIpa = phonemizer.toMisakiIpa(candidate, g2pFile)
                val candidateTokens = encodeIpaTokens(candidateIpa, vocab, maxTokens = maxTokens + 1)
                if (candidateTokens.size > maxTokens) {
                    if (currentTokens.isNotEmpty()) result.add(KittenAudioChunk(currentTokens, 200))
                    val singleIpa = phonemizer.toMisakiIpa(word, g2pFile)
                    val singleTokens = encodeIpaTokens(singleIpa, vocab, maxTokens = maxTokens + 1)
                    require(singleTokens.size <= maxTokens) {
                        "A single word exceeds KittenTTS's $maxTokens-phoneme input limit."
                    }
                    currentText = word
                    currentTokens = singleTokens
                } else {
                    currentText = candidate
                    currentTokens = candidateTokens
                }
            }
            if (currentTokens.isNotEmpty()) result.add(KittenAudioChunk(currentTokens, sentencePause))
        }
        return result
    }

    /**
     * Pre-run one short Piper inference after the pack is installed. This loads
     * ONNX, parses the voice configuration and warms the CPU kernels before the
     * first user-facing utterance.
     */
    suspend fun prewarmPiper(voiceId: String): Result<Unit> =
        prewarmVits(TtsProvider.PIPER, voiceId)

    suspend fun prewarmSherpa(voiceId: String): Result<Unit> =
        prewarmVits(TtsProvider.SHERPA, voiceId)

    private suspend fun prewarmVits(provider: TtsProvider, voiceId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val voiceKey = resolvePiperVoiceKey(provider, voiceId)
                synchronized(piperWarmupLock) {
                    val cacheKey = "${provider.envKey}:$voiceKey"
                    if (!warmedPiperKeys.contains(cacheKey)) {
                        val modelFile = modelManager.piperModelFile(voiceKey)
                        val configFile = modelManager.piperConfigFile(voiceKey)
                        val g2pFile = modelManager.sharedG2pLexiconFile()
                        require(modelFile.isFile && configFile.isFile && g2pFile.isFile) {
                            "${provider.displayName} voice pack is incomplete; download the selected voice first."
                        }
                        val cfg = JSONObject(configFile.readText(Charsets.UTF_8))
                        val inf = cfg.optJSONObject("inference")
                        val noiseScale = inf?.optDouble("noise_scale", 0.667)?.toFloat() ?: 0.667f
                        val lengthScale = inf?.optDouble("length_scale", 1.0)?.toFloat() ?: 1.0f
                        val noiseW = inf?.optDouble("noise_w", 0.8)?.toFloat() ?: 0.8f
                        val idMap = cfg.getJSONObject("phoneme_id_map")
                        val phonemeMap = HashMap<String, List<Long>>(idMap.length())
                        val keys = idMap.keys()
                        while (keys.hasNext()) {
                            val symbol = keys.next()
                            val array = idMap.getJSONArray(symbol)
                            phonemeMap[symbol] = List(array.length()) { index -> array.getLong(index) }
                        }
                        val session = getOrLoadSession(modelFile)
                        val ipa = phonemizer.toPiperIpa("JARVIS is ready.", g2pFile)
                        val ids = encodePiperIds(ipa, phonemeMap)
                        require(ids.size > 2) { "${provider.displayName} warm-up produced no phoneme IDs." }
                        val pcm = inferPiperVits(session, ids, noiseScale, lengthScale, noiseW)
                        require(pcm.isNotEmpty()) { "${provider.displayName} warm-up inference returned no audio." }
                        warmedPiperKeys.add(cacheKey)
                    }
                }
            }
        }

    private fun inferStyleTts2(
        session: OrtSession,
        tokens: List<Long>,
        styleTable: NpzVoiceReader.VoiceStyleTable,
        speed: Float
    ): FloatArray {
        val inputInfo = session.inputInfo
        val tokenKey = if (inputInfo.containsKey("input_ids")) "input_ids" else "tokens"
        val padded = LongArray(tokens.size + 2)
        padded[0] = 0L
        for (i in tokens.indices) padded[i + 1] = tokens[i]
        padded[padded.lastIndex] = 0L

        val tokenTensor = createTokenTensor(padded, inputInfo[tokenKey]?.info as? TensorInfo)
        val styleRow = styleTable.styleRowForTokenCount(tokens.size)
        val styleTensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(styleRow),
            longArrayOf(1L, styleRow.size.toLong())
        )
        val speedTensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(floatArrayOf(speed)),
            longArrayOf(1L)
        )

        return try {
            val inputs = mapOf(
                tokenKey to tokenTensor,
                "style" to styleTensor,
                "speed" to speedTensor
            )
            session.run(inputs).use { result ->
                val outVal = result[0].value
                trimSilence(flattenAudioOutput(outVal), sampleRate = 24_000)
            }
        } finally {
            tokenTensor.close()
            styleTensor.close()
            speedTensor.close()
        }
    }

    private fun inferPiperVits(
        session: OrtSession,
        ids: LongArray,
        noiseScale: Float,
        lengthScale: Float,
        noiseW: Float
    ): FloatArray {
        val inputTensor = OnnxTensor.createTensor(
            env,
            LongBuffer.wrap(ids),
            longArrayOf(1L, ids.size.toLong())
        )
        val lengthsTensor = OnnxTensor.createTensor(
            env,
            LongBuffer.wrap(longArrayOf(ids.size.toLong())),
            longArrayOf(1L)
        )
        val scalesTensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(floatArrayOf(noiseScale, lengthScale, noiseW)),
            longArrayOf(3L)
        )
        val sidTensor = if (session.inputInfo.containsKey("sid")) {
            OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(0L)), longArrayOf(1L))
        } else {
            null
        }

        return try {
            val inputs = LinkedHashMap<String, OnnxTensor>()
            inputs["input"] = inputTensor
            inputs["input_lengths"] = lengthsTensor
            inputs["scales"] = scalesTensor
            if (sidTensor != null) inputs["sid"] = sidTensor

            session.run(inputs).use { result ->
                trimSilence(flattenAudioOutput(result[0].value), sampleRate = 22_050)
            }
        } finally {
            inputTensor.close()
            lengthsTensor.close()
            scalesTensor.close()
            sidTensor?.close()
        }
    }

    private fun createTokenTensor(padded: LongArray, info: TensorInfo?): OnnxTensor {
        return if (info?.type == OnnxJavaType.INT32) {
            val ints = IntArray(padded.size) { padded[it].toInt() }
            OnnxTensor.createTensor(env, IntBuffer.wrap(ints), longArrayOf(1L, ints.size.toLong()))
        } else {
            OnnxTensor.createTensor(env, LongBuffer.wrap(padded), longArrayOf(1L, padded.size.toLong()))
        }
    }

    private fun flattenAudioOutput(value: Any?): FloatArray {
        return when (value) {
            is FloatArray -> value
            is Array<*> -> {
                val chunks = ArrayList<FloatArray>()
                var total = 0
                fun collect(node: Any?) {
                    when (node) {
                        is FloatArray -> {
                            chunks.add(node)
                            total += node.size
                        }
                        is Array<*> -> node.forEach { collect(it) }
                    }
                }
                collect(value)
                val merged = FloatArray(total)
                var pos = 0
                for (c in chunks) {
                    System.arraycopy(c, 0, merged, pos, c.size)
                    pos += c.size
                }
                merged
            }
            else -> FloatArray(0)
        }
    }

    private fun trimSilence(audio: FloatArray, sampleRate: Int, threshold: Float = 0.008f): FloatArray {
        if (audio.isEmpty()) return audio

        var peak = 0f
        for (sample in audio) peak = max(peak, abs(sample))
        if (peak <= threshold) return audio

        // Use a short-window RMS gate instead of a single-sample threshold. VITS models
        // can emit a low-level noisy tail after a full stop; one stray sample previously
        // kept several seconds of that tail in the playback buffer.
        val window = max(1, (sampleRate * 0.02f).toInt())
        val gate = max(threshold, peak * 0.025f)
        var firstActive = -1
        var lastActive = -1
        var sumSquares = 0.0
        var cursor = 0
        while (cursor < audio.size) {
            val end = min(audio.size, cursor + window)
            sumSquares = 0.0
            for (i in cursor until end) {
                val value = audio[i].toDouble()
                sumSquares += value * value
            }
            val rms = kotlin.math.sqrt(sumSquares / (end - cursor).coerceAtLeast(1))
            if (rms >= gate) {
                if (firstActive < 0) firstActive = cursor
                lastActive = end
            }
            cursor = end
        }
        if (firstActive < 0 || lastActive <= firstActive) return audio

        val padStart = (0.02f * sampleRate).toInt()
        // Retain 180 ms after the last voiced window for natural consonant release,
        // but discard long model-generated silence/noise tails.
        val padEnd = (0.18f * sampleRate).toInt()
        val start = max(0, firstActive - padStart)
        val end = min(audio.size, lastActive + padEnd)
        return if (end > start) audio.copyOfRange(start, end) else audio
    }

    /**
     * Lightweight breathy whisper DSP filter for Kokoro's `jarvis_whisper` voice preset.
     */
    private fun applyWhisperTexture(audio: FloatArray): FloatArray {
        val out = FloatArray(audio.size)
        var prev = 0f
        var envFollow = 0f
        for (i in audio.indices) {
            val x = audio[i]
            val hp = x - 0.85f * prev
            prev = x
            envFollow = 0.96f * envFollow + 0.04f * abs(x)
            val noise = (Random.nextFloat() * 2f - 1f) * envFollow * 1.4f
            out[i] = (0.55f * noise + 0.45f * hp).coerceIn(-1f, 1f)
        }
        return out
    }

    private fun playPcmBlocking(samples: FloatArray, sampleRate: Int, myGen: Int) {
        if (samples.isEmpty() || generation.get() != myGen) return
        val pcm16 = ShortArray(samples.size) { i ->
            val v = samples[i]
            val clamped = if (v.isNaN() || v.isInfinite()) 0f else v.coerceIn(-1f, 1f)
            (clamped * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(max(minBuf, 16_384))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        activeTrack = track
        try {
            track.setPlaybackParams(
                PlaybackParams()
                    .setSpeed(playbackSpeed)
                    .setPitch(playbackPitch)
            )
            track.play()
            var offset = 0
            val step = 2048
            while (offset < pcm16.size && generation.get() == myGen) {
                val count = min(step, pcm16.size - offset)
                val written = track.write(pcm16, offset, count)
                if (written <= 0) break
                offset += written
            }
            if (generation.get() == myGen) {
                // AudioTrack.write() only queues PCM. Wait for the playback head
                // to consume every frame before stopping/releasing the track.
                val expectedFrames = pcm16.size.toLong()
                val audioDurationMs = (expectedFrames * 1000L / sampleRate.coerceAtLeast(1) / playbackSpeed.coerceAtLeast(0.1f)).toLong().coerceAtLeast(1L)
                val deadlineNanos = System.nanoTime() +
                    (audioDurationMs + 2_000L) * 1_000_000L
                var playedFrames = 0L
                while (generation.get() == myGen && playedFrames < expectedFrames) {
                    playedFrames = track.playbackHeadPosition.toLong() and 0xffffffffL
                    if (playedFrames >= expectedFrames) break
                    if (System.nanoTime() >= deadlineNanos) {
                        error("AudioTrack playback drain timed out ($playedFrames/$expectedFrames frames).")
                    }
                    Thread.sleep(10L)
                }
            }
        } finally {
            if (activeTrack === track) activeTrack = null
            runCatching {
                track.stop()
                track.release()
            }
        }
    }

    private fun playSilenceBlocking(durationMs: Int, sampleRate: Int, myGen: Int) {
        if (generation.get() != myGen) return
        runCatching { Thread.sleep(durationMs.toLong()) }
    }

    private fun decodePcm16Wav(wav: ByteArray): Pair<FloatArray, Int> {
        if (wav.size <= 44) return FloatArray(0) to 24_000
        val sampleRate = (wav[24].toInt() and 0xFF) or
            ((wav[25].toInt() and 0xFF) shl 8) or
            ((wav[26].toInt() and 0xFF) shl 16) or
            ((wav[27].toInt() and 0xFF) shl 24)
        var offset = 12
        var dataOffset = 44
        var dataSize = wav.size - 44
        while (offset + 8 <= wav.size) {
            val tag = String(wav, offset, 4, Charsets.US_ASCII)
            val chunkLen = (wav[offset + 4].toInt() and 0xFF) or
                ((wav[offset + 5].toInt() and 0xFF) shl 8) or
                ((wav[offset + 6].toInt() and 0xFF) shl 16) or
                ((wav[offset + 7].toInt() and 0xFF) shl 24)
            if (tag == "data") {
                dataOffset = offset + 8
                dataSize = min(chunkLen, wav.size - dataOffset)
                break
            }
            offset += 8 + chunkLen
        }
        val numSamples = dataSize / 2
        val out = FloatArray(numSamples)
        for (i in 0 until numSamples) {
            val lo = wav[dataOffset + i * 2].toInt() and 0xFF
            val hi = wav[dataOffset + i * 2 + 1].toInt()
            val sample = (hi shl 8) or lo
            out[i] = (sample / 32768f).coerceIn(-1f, 1f)
        }
        return out to sampleRate.coerceIn(8_000, 48_000)
    }

    private fun getOrLoadSession(modelFile: File): OrtSession {
        val path = modelFile.absolutePath
        synchronized(sessionLock) {
            if (cachedModelPath == path && cachedSession != null) {
                return cachedSession!!
            }
            runCatching { cachedSession?.close() }
            cachedSession = null
            cachedModelPath = null

            // Keep inference bounded on low-memory mobile devices. More worker threads
            // increase contention and native scratch-buffer memory without helping this small model.
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            val session = try {
                env.createSession(path, opts)
            } finally {
                opts.close()
            }
            cachedSession = session
            cachedModelPath = path
            return session
        }
    }

    private fun getOrLoadVoice(archiveFile: File, voiceName: String): NpzVoiceReader.VoiceStyleTable {
        val cacheKey = "${archiveFile.absolutePath}::$voiceName"
        synchronized(voiceLock) {
            if (cachedVoiceKey == cacheKey && cachedVoiceTable != null) {
                return cachedVoiceTable!!
            }
            val loaded = NpzVoiceReader.loadVoice(archiveFile, voiceName)
            cachedVoiceKey = cacheKey
            cachedVoiceTable = loaded
            return loaded
        }
    }

    private fun loadVocabJson(file: File): Map<String, Long> =
        parseVocabObject(JSONObject(file.readText(Charsets.UTF_8)))

    private fun parseVocabObject(obj: JSONObject): Map<String, Long> {
        val map = HashMap<String, Long>(obj.length())
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            map[k] = obj.getLong(k)
        }
        return map
    }

    private fun encodeIpaTokens(ipa: String, vocab: Map<String, Long>, maxTokens: Int): List<Long> {
        val out = ArrayList<Long>(ipa.length)
        for (ch in ipa) {
            val id = vocab[ch.toString()] ?: continue
            out.add(id)
            if (out.size >= maxTokens) break
        }
        return out
    }

    private fun encodePiperIds(ipa: String, phonemeMap: Map<String, List<Long>>): LongArray {
        val bos = phonemeMap["^"] ?: listOf(1L)
        val eos = phonemeMap["$"] ?: listOf(2L)
        val pad = phonemeMap["_"] ?: listOf(0L)

        val ids = ArrayList<Long>(ipa.length * 2 + 8)
        ids.addAll(bos)
        ids.addAll(pad)

        var i = 0
        while (i < ipa.length) {
            val two = if (i + 1 < ipa.length) ipa.substring(i, i + 2) else null
            val matched = if (two != null && phonemeMap.containsKey(two)) {
                i += 2
                phonemeMap[two]!!
            } else {
                val one = ipa[i].toString()
                i += 1
                phonemeMap[one]
            }
            if (matched != null) {
                ids.addAll(matched)
                ids.addAll(pad)
            }
        }
        ids.addAll(eos)
        return ids.toLongArray()
    }

    private fun splitSentences(text: String, maxWords: Int): List<String> {
        val sentences = text.split(Regex("(?<=[.!?])\\s+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (sentences.isEmpty()) return listOf(text.trim()).filter { it.isNotEmpty() }

        val out = ArrayList<String>()
        for (s in sentences) {
            val words = s.split(Regex("\\s+"))
            if (words.size <= maxWords) {
                out.add(s)
            } else {
                var idx = 0
                while (idx < words.size) {
                    val end = min(words.size, idx + maxWords)
                    out.add(words.subList(idx, end).joinToString(" "))
                    idx = end
                }
            }
        }
        return out
    }

    /**
     * Exact `phonon_chunk_text()` contract from `voice/tts_manager.py`:
     * first ~50 words, then ~15-word sentence-aligned chunks for streaming ZIP-Say playback.
     */
    private fun phononChunkText(text: String): List<String> {
        val sentences = splitSentences(text, maxWords = 20)
        if (sentences.isEmpty()) return emptyList()
        val result = ArrayList<String>()
        val buf = StringBuilder()
        var wordCount = 0
        var target = 50

        for (s in sentences) {
            val w = s.split(Regex("\\s+")).size
            if (wordCount > 0 && wordCount + w > target) {
                result.add(buf.toString().trim())
                buf.clear()
                wordCount = 0
                target = 15
            }
            if (buf.isNotEmpty()) buf.append(' ')
            buf.append(s)
            wordCount += w
        }
        if (buf.isNotEmpty()) result.add(buf.toString().trim())
        return result
    }

    private fun resolvePiperVoiceKey(provider: TtsProvider, voiceId: String): String = when (provider) {
        TtsProvider.SHERPA, TtsProvider.SAY -> {
            if (voiceId.equals("bryce", ignoreCase = true) || voiceId.contains("bryce", ignoreCase = true)) {
                "en_US-bryce-medium"
            } else {
                "en_GB-alan-medium"
            }
        }
        TtsProvider.PIPER -> voiceId.trim()
            .takeIf { Regex("^[A-Za-z]{2,3}_[A-Za-z]{2,3}-[A-Za-z0-9_]+-(low|medium|high|x_low)$").matches(it) }
            ?: "en_GB-alan-medium"
        else -> "en_GB-alan-medium"
    }

    private fun validateHttpUrl(raw: String): String {
        val clean = raw.trim().trimEnd('/')
        val uri = runCatching { URI(clean) }.getOrNull() ?: error("Invalid Phonon URL")
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        if (scheme != "http" && scheme != "https") error("Phonon URL must start with http:// or https://")
        if (uri.host.isNullOrBlank()) error("Phonon URL is missing a valid host")
        return clean
    }

    companion object {
        val KITTEN_VOICES = listOf(
            VoicePresetOption("otis_en", "Otis (Default · JARVIS)"),
            VoicePresetOption("frank_en", "Frank (Male EN)"),
            VoicePresetOption("eleanor_en", "Eleanor (Female EN)"),
            VoicePresetOption("edith_en", "Edith (Female EN)")
        )

        val KOKORO_VOICES = listOf(
            VoicePresetOption("am_eric", "Eric (US · Default)"),
            VoicePresetOption("bm_george", "George (UK Male)"),
            VoicePresetOption("bm_daniel", "Daniel (UK Male)"),
            VoicePresetOption("bm_lewis", "Lewis (UK Male)"),
            VoicePresetOption("bm_fable", "Fable (UK)"),
            VoicePresetOption("jarvis_whisper", "JARVIS Whisper (DSP)"),
            VoicePresetOption("af_heart", "Heart (US Female)"),
            VoicePresetOption("bf_emma", "Emma (UK Female)"),
            VoicePresetOption("bf_alice", "Alice (UK Female)")
        )

        val SHERPA_VOICES = listOf(
            VoicePresetOption("alan", "Alan (UK · Default)"),
            VoicePresetOption("bryce", "Bryce (US)")
        )

        val PIPER_VOICES = listOf(
            VoicePresetOption("en_GB-alan-medium", "Alan (UK · Default)"),
            VoicePresetOption("en_GB-northern_english_male-medium", "Northern Male (UK)"),
            VoicePresetOption("en_GB-cori-medium", "Cori (UK Female)"),
            VoicePresetOption("en_US-bryce-medium", "Bryce (US Male)")
        )

        val PHONON_VOICES = listOf(
            VoicePresetOption("edwin", "Edwin (Default)"),
            VoicePresetOption("toby", "Toby"),
            VoicePresetOption("aldric", "Aldric"),
            VoicePresetOption("trevor", "Trevor"),
            VoicePresetOption("hugh", "Hugh"),
            VoicePresetOption("spencer", "Spencer"),
            VoicePresetOption("bramwell", "Bramwell"),
            VoicePresetOption("default", "Default")
        )
    }
}
