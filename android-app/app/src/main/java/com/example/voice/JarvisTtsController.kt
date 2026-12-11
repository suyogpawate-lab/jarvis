package com.example.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.model.JarvisSettings
import com.example.model.TtsProvider
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

data class NativeVoiceOption(
    val name: String,
    val label: String
)

/**
 * Unified 100% standalone JARVIS TTS controller supporting ALL 7 engines from
 * `suyogpawate-lab/jarvis/voice/tts_manager.py` plus instant offline Android TTS — ZERO Termux:
 *  - `EDGE_NEURAL`: Native WebSocket (`en-GB-RyanNeural`, `-20Hz`, `-6%`)
 *  - `KITTEN`: On-device ONNX Runtime (`KittenTTS 2 Pico`, 24kHz)
 *  - `KOKORO`: On-device ONNX Runtime (`Kokoro-82M INT8`, 157 voices, 24kHz)
 *  - `PIPER`: On-device ONNX Runtime (full English Piper VITS catalogue, 22.05kHz)
 *  - `PHONON`: Persistent local ARM64 Phonon 31M Q8 worker (`edwin`, `toby`, `aldric`, …)
 *  - `ANDROID_NEURAL`: Android's configured default TextToSpeech engine/voice (no app-level voice override)
 */
class JarvisTtsController(
    context: Context,
    val modelManager: TtsModelManager,
    private val onSpeakingChanged: (Boolean, String) -> Unit
) {
    private val edgeClient = EdgeNeuralTtsClient(context.applicationContext)
    private val onnxEngine = OnnxNeuralTtsEngine(modelManager)
    private val phononEngine = PhononNativeTtsEngine(context.applicationContext, modelManager)

    @Volatile
    private var localReady = false

    private val localReadySignal = CompletableDeferred<Boolean>()
    private val localUtteranceWaiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    private val localTts: TextToSpeech = run {
        val appContext = context.applicationContext
        val listener = TextToSpeech.OnInitListener { status ->
            localReady = (status == TextToSpeech.SUCCESS)
            if (localReady) {
                applyJarvisVoiceProfile()
            }
            if (!localReadySignal.isCompleted) localReadySignal.complete(localReady)
        }
        // Use Android's default-engine constructor rather than pinning an engine package.
        // This lets the platform apply its current Text-to-speech output configuration,
        // including the engine/voice selected in Android Settings.
        TextToSpeech(appContext, listener)
    }

    suspend fun fetchEdgeVoiceCatalog(): List<EdgeVoiceOption> = edgeClient.fetchVoiceCatalog()

    // Android system mode always follows the voice configured in Android Settings.
    fun setPreferredNativeVoice(voiceName: String) = Unit

    suspend fun prewarmPiper(voiceId: String, onLog: (String, Boolean) -> Unit = { _, _ -> }) {
        if (!modelManager.isPackInstalled(TtsProvider.PIPER, voiceId)) return
        onnxEngine.prewarmPiper(voiceId).onSuccess {
            onLog("Piper VITS model and ONNX kernels are warmed for $voiceId.", false)
        }.onFailure { error -> onLog("Piper warm-up failed: ${error.message ?: error.javaClass.simpleName}", true) }
    }

    suspend fun prewarmKitten(voiceId: String, onLog: (String, Boolean) -> Unit = { _, _ -> }) {
        if (!modelManager.isPackInstalled(TtsProvider.KITTEN, voiceId)) return
        onnxEngine.prewarmKitten(voiceId).onSuccess {
            onLog("KittenTTS model, voice table, and first inference are warmed for $voiceId.", false)
        }.onFailure { error -> onLog("KittenTTS warm-up failed: ${error.message ?: error.javaClass.simpleName}", true) }
    }

    suspend fun prewarmSelected(
        settings: JarvisSettings,
        onLog: (String, Boolean) -> Unit = { _, _ -> }
    ): Boolean {
        return when (settings.ttsProvider) {
            TtsProvider.KITTEN -> {
                if (!modelManager.isPackInstalled(TtsProvider.KITTEN, settings.kittenVoice)) {
                    onLog("KittenTTS warm-up deferred until its voice pack is downloaded.", false)
                    false
                } else {
                    val result = onnxEngine.prewarmKitten(settings.kittenVoice)
                    result.onSuccess {
                        onLog("KittenTTS model, selected voice and inference kernels warmed in background.", false)
                    }.onFailure {
                        onLog("KittenTTS warm-up failed: ${it.message ?: it.javaClass.simpleName}", true)
                    }
                    result.isSuccess
                }
            }
            TtsProvider.KOKORO -> {
                if (!modelManager.isPackInstalled(TtsProvider.KOKORO, settings.kokoroVoice)) {
                    onLog("Kokoro warm-up deferred until its voice pack is downloaded.", false)
                    false
                } else {
                    val result = onnxEngine.prewarmKokoro(settings.kokoroVoice)
                    result.onSuccess {
                        onLog("Kokoro model, selected voice and inference kernels warmed in background.", false)
                    }.onFailure {
                        onLog("Kokoro warm-up failed: ${it.message ?: it.javaClass.simpleName}", true)
                    }
                    result.isSuccess
                }
            }
            TtsProvider.PIPER -> {
                if (!modelManager.isPackInstalled(TtsProvider.PIPER, settings.piperVoice)) {
                    onLog("Piper warm-up deferred until its selected voice is downloaded.", false)
                    false
                } else {
                    val result = onnxEngine.prewarmPiper(settings.piperVoice)
                    result.onSuccess {
                        onLog("Piper VITS model and ONNX kernels are warmed for ${settings.piperVoice}.", false)
                    }.onFailure {
                        onLog("Piper warm-up failed: ${it.message ?: it.javaClass.simpleName}", true)
                    }
                    result.isSuccess
                }
            }
            TtsProvider.SHERPA, TtsProvider.SAY -> {
                if (!modelManager.isPackInstalled(settings.ttsProvider, settings.sherpaVoice)) {
                    onLog("Sherpa warm-up deferred until its selected voice is downloaded.", false)
                    false
                } else {
                    val result = onnxEngine.prewarmSherpa(settings.sherpaVoice)
                    result.onSuccess {
                        onLog("Sherpa VITS model and selected voice warmed in background.", false)
                    }.onFailure {
                        onLog("Sherpa warm-up failed: ${it.message ?: it.javaClass.simpleName}", true)
                    }
                    result.isSuccess
                }
            }
            TtsProvider.ANDROID_NEURAL -> {
                val ready = withTimeoutOrNull(8_000L) { localReadySignal.await() } == true
                onLog(
                    if (ready) "Android system TTS engine initialized using the device-configured voice."
                    else "Android system TTS initialization is still pending.",
                    !ready
                )
                ready
            }
            TtsProvider.EDGE_NEURAL -> {
                val result = edgeClient.prewarm(
                    voiceName = settings.edgeVoiceName,
                    pitch = edgePitch(settings.ttsPitch),
                    rate = edgeRate(settings.ttsSpeed)
                )
                result.onSuccess {
                    onLog("Edge Neural TTS connection and voice synthesis warmed in background.", false)
                }.onFailure {
                    onLog("Edge Neural TTS warm-up failed: ${it.message ?: it.javaClass.simpleName}", true)
                }
                result.isSuccess
            }
            TtsProvider.PHONON -> {
                if (!modelManager.isPackInstalled(TtsProvider.PHONON, settings.phononVoice)) {
                    onLog("Phonon warm-up deferred until its model and selected voice are downloaded.", false)
                    false
                } else {
                    val result = phononEngine.prewarm(settings.phononVoice)
                    result.onSuccess {
                        onLog("Phonon model, voice embeddings and first synthesis are warmed in the background.", false)
                    }.onFailure {
                        onLog("Phonon background warm-up unavailable: ${it.message ?: it.javaClass.simpleName}", true)
                    }
                    result.isSuccess
                }
            }
        }
    }

    fun getAvailableEnglishVoices(): List<NativeVoiceOption> = emptyList()

    private fun applyJarvisVoiceProfile() {
        runCatching {
            // Do not assign TextToSpeech.voice, language, pitch or rate here.
            // Android's configured engine and voice remain authoritative.
            localTts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { onSpeakingChanged(true, "android-system") }
                override fun onDone(utteranceId: String?) {
                    utteranceId?.let { localUtteranceWaiters.remove(it)?.complete(true) }
                    onSpeakingChanged(false, "android-system")
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    utteranceId?.let { localUtteranceWaiters.remove(it)?.complete(false) }
                    onSpeakingChanged(false, "android-system")
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    utteranceId?.let { localUtteranceWaiters.remove(it)?.complete(false) }
                    onSpeakingChanged(false, "android-system")
                }
                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    utteranceId?.let { localUtteranceWaiters.remove(it)?.complete(false) }
                    onSpeakingChanged(false, "android-system")
                }
            })
        }
    }
    suspend fun speak(
        text: String,
        settings: JarvisSettings,
        onDownloadProgress: (TtsDownloadProgress?) -> Unit = {},
        onLog: (String, Boolean) -> Unit
    ) {
        val clean = sanitizeForSpeech(text)
        if (clean.isBlank()) {
            onSpeakingChanged(false, "empty")
            return
        }

        // Stop any currently playing utterance first
        edgeClient.interrupt()
        onnxEngine.interrupt()
        runCatching { localTts.stop() }

        val provider = settings.ttsProvider
        onLog("Selected TTS engine: ${provider.displayName}.", false)
        onnxEngine.setPlaybackParameters(settings.ttsSpeed, settings.ttsPitch)

        // Ensure ONNX pack is downloaded on-demand if needed
        if (provider.requiresOnnxPack) {
            val voiceHint = when (provider) {
                TtsProvider.SHERPA, TtsProvider.SAY -> settings.sherpaVoice
                TtsProvider.PIPER -> settings.piperVoice
                TtsProvider.KOKORO -> settings.kokoroVoice
                TtsProvider.PHONON -> settings.phononVoice
                else -> ""
            }
            if (!modelManager.isPackInstalled(provider, voiceHint)) {
                onLog("Downloading ${provider.displayName} (${provider.approxSizeLabel}) on-device…", false)
                val dl = modelManager.ensurePackDownloaded(provider, voiceHint) { prog ->
                    onDownloadProgress(prog)
                }
                onDownloadProgress(null)
                if (dl.isFailure) {
                    val err = dl.exceptionOrNull()?.message ?: "Download failed"
                    onLog("${provider.displayName} download failed ($err).", true)
                    if (settings.fallbackAndroidTts) {
                        fallbackSpeak(clean, settings, onLog)
                    } else {
                        onSpeakingChanged(false, "download-failed")
                    }
                    return
                }
            }
        }

        if (provider == TtsProvider.PIPER) {
            // A just-downloaded model must be loaded and inferred once before
            // the actual reply; later calls are cache hits.
            val warmup = onnxEngine.prewarmPiper(settings.piperVoice)
            warmup.onFailure { error ->
                onLog("Piper pre-warm failed: ${error.message ?: error.javaClass.simpleName}", true)
            }
        }

        val result: Result<Unit> = when (provider) {
            TtsProvider.EDGE_NEURAL -> {
                val voice = settings.edgeVoiceName.ifBlank { EdgeNeuralTtsClient.DEFAULT_VOICE }
                onLog("Speaking via Edge Neural TTS ($voice · pitch ${settings.ttsPitch}x · speed ${settings.ttsSpeed}x)", false)
                edgeClient.speak(
                    text = clean,
                    voiceName = voice,
                    pitch = edgePitch(settings.ttsPitch),
                    rate = edgeRate(settings.ttsSpeed),
                    onPlaybackStarted = { onSpeakingChanged(true, "edge:$voice") },
                    onPlaybackFinished = { onSpeakingChanged(false, "edge:$voice") }
                )
            }

            TtsProvider.KITTEN -> {
                val voice = settings.kittenVoice.ifBlank { "otis_en" }
                onLog("Speaking locally via KittenTTS 2 Pico ONNX ($voice · 24kHz)", false)
                val warmup = onnxEngine.prewarmKitten(voice)
                warmup.onFailure { error ->
                    onLog("KittenTTS pre-warm failed: ${error.message ?: error.javaClass.simpleName}", true)
                }
                onnxEngine.speakKitten(
                    text = clean,
                    voiceId = voice,
                    speed = (0.88f * settings.ttsSpeed).coerceIn(0.6f, 1.6f),
                    onPlaybackStarted = { onSpeakingChanged(true, "kitten:$voice") },
                    onPlaybackFinished = { onSpeakingChanged(false, "kitten:$voice") }
                )
            }

            TtsProvider.KOKORO -> {
                val voice = settings.kokoroVoice.ifBlank { "am_eric" }
                onLog("Speaking locally via Kokoro-82M ONNX ($voice · 24kHz)", false)
                onnxEngine.prewarmKokoro(voice).onFailure { error ->
                    onLog("Kokoro pre-warm failed: ${error.message ?: error.javaClass.simpleName}", true)
                }
                onnxEngine.speakKokoro(
                    text = clean,
                    voiceId = voice,
                    speed = settings.ttsSpeed.coerceIn(0.6f, 1.6f),
                    onPlaybackStarted = { onSpeakingChanged(true, "kokoro:$voice") },
                    onPlaybackFinished = { onSpeakingChanged(false, "kokoro:$voice") }
                )
            }

            TtsProvider.SHERPA -> {
                val voice = settings.sherpaVoice.ifBlank { "alan" }
                onLog("Speaking locally via Sherpa VITS ONNX ($voice · 22kHz)", false)
                onnxEngine.prewarmSherpa(voice).onFailure { error ->
                    onLog("Sherpa pre-warm failed: ${error.message ?: error.javaClass.simpleName}", true)
                }
                onnxEngine.speakPiperOrSherpa(
                    text = clean,
                    provider = TtsProvider.SHERPA,
                    voiceId = voice,
                    chunkedZipSay = false,
                    onPlaybackStarted = { onSpeakingChanged(true, "sherpa:$voice") },
                    onPlaybackFinished = { onSpeakingChanged(false, "sherpa:$voice") }
                )
            }

            TtsProvider.PIPER -> {
                val voice = settings.piperVoice.ifBlank { "en_GB-alan-medium" }
                onLog("Speaking locally via Piper VITS ONNX ($voice · 22kHz)", false)
                onnxEngine.speakPiperOrSherpa(
                    text = clean,
                    provider = TtsProvider.PIPER,
                    voiceId = voice,
                    chunkedZipSay = false,
                    onPlaybackStarted = { onSpeakingChanged(true, "piper:$voice") },
                    onPlaybackFinished = { onSpeakingChanged(false, "piper:$voice") }
                )
            }

            TtsProvider.SAY -> {
                val voice = settings.sherpaVoice.ifBlank { "alan" }
                onLog("Streaming locally via ZIP-Say chunked VITS ONNX ($voice)", false)
                onnxEngine.prewarmSherpa(voice).onFailure { error ->
                    onLog("ZIP-Say pre-warm failed: ${error.message ?: error.javaClass.simpleName}", true)
                }
                onnxEngine.speakPiperOrSherpa(
                    text = clean,
                    provider = TtsProvider.SAY,
                    voiceId = voice,
                    chunkedZipSay = true,
                    onPlaybackStarted = { onSpeakingChanged(true, "say:$voice") },
                    onPlaybackFinished = { onSpeakingChanged(false, "say:$voice") }
                )
            }

            TtsProvider.PHONON -> {
                val voice = settings.phononVoice.ifBlank { "edwin" }
                onLog("Speaking locally via Phonon 31M ARM64 worker ($voice · Q8)", false)
                phononEngine.prewarm(voice).onFailure { error ->
                    onLog("Phonon pre-warm failed: ${error.message ?: error.javaClass.simpleName}", true)
                }
                phononEngine.speak(
                    text = clean,
                    voice = voice,
                    speed = settings.ttsSpeed,
                    pitch = settings.ttsPitch,
                    onPlaybackStarted = { onSpeakingChanged(true, "phonon:$voice") },
                    onPlaybackFinished = { onSpeakingChanged(false, "phonon:$voice") }
                )
            }

            TtsProvider.ANDROID_NEURAL -> {
                if (speakLocal(clean, settings, onLog)) Result.success(Unit)
                else Result.failure(IllegalStateException("Android TextToSpeech did not become ready."))
            }
        }

        if (result.isFailure) {
            val err = result.exceptionOrNull()?.message ?: "${provider.displayName} unavailable"
            onLog("${provider.displayName} failed ($err).", true)
            if (settings.fallbackAndroidTts) {
                fallbackSpeak(clean, settings, onLog)
            } else {
                onSpeakingChanged(false, "tts-failed")
            }
        }
    }

    private suspend fun fallbackSpeak(
        clean: String,
        settings: JarvisSettings,
        onLog: (String, Boolean) -> Unit
    ) {
        // The setting is specifically "fallback to Android TTS". Never route a failed
        // local engine through Edge: that silently changes providers and can hide Phonon errors.
        if (settings.ttsProvider == TtsProvider.ANDROID_NEURAL) {
            onSpeakingChanged(false, "tts-failed")
            return
        }
        onLog("Selected engine failed; falling back to Android system TTS (not Edge).", true)
        if (!speakLocal(clean, settings, onLog)) {
            onSpeakingChanged(false, "tts-failed")
        }
    }

    private suspend fun speakLocal(text: String, settings: JarvisSettings, onLog: (String, Boolean) -> Unit): Boolean {
        if (!localReady) {
            val initialized = withTimeoutOrNull(5_000L) { localReadySignal.await() } == true
            localReady = initialized
            if (!initialized) {
                onLog("Android TextToSpeech initialization timed out after waiting; no audio was played.", true)
                onSpeakingChanged(false, "offline-not-ready")
                return false
            }
        }
        val engineName = runCatching { localTts.defaultEngine }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: "Android default engine"
        val activeName = runCatching {
            localTts.voice?.let { "${it.name} / ${it.locale.toLanguageTag()}" }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Android system default voice"
        // No app-side voice, locale, pitch, or rate assignment is made here.
        onLog("Speaking via Android system-selected TTS engine ($engineName), voice ($activeName)", false)
        val utteranceId = "jarvis_${UUID.randomUUID()}"
        val completion = CompletableDeferred<Boolean>()
        localUtteranceWaiters[utteranceId] = completion
        val status = localTts.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (status != TextToSpeech.SUCCESS) {
            localUtteranceWaiters.remove(utteranceId)
            onLog("Offline Android TTS speak() failed (code=$status).", true)
            onSpeakingChanged(false, "offline-error")
            return false
        }
        val completed = withTimeoutOrNull(120_000L) { completion.await() } == true
        localUtteranceWaiters.remove(utteranceId)
        if (!completed) {
            runCatching { localTts.stop() }
            onLog("Android system TTS did not report utterance completion.", true)
            onSpeakingChanged(false, "offline-timeout")
            return false
        }
        return true
    }

    private fun edgeRate(speed: Float): String {
        val percent = (((speed.coerceIn(0.6f, 1.6f) - 1.0f) * 100f) - 6f).roundToInt()
        return if (percent > 0) "+${percent}%" else "${percent}%"
    }

    private fun edgePitch(pitch: Float): String {
        val hz = (-20f + (pitch.coerceIn(0.6f, 1.6f) - 1.0f) * 100f).roundToInt()
        return if (hz > 0) "+${hz}Hz" else "${hz}Hz"
    }

    fun interrupt(onLog: (String) -> Unit) {
        edgeClient.interrupt()
        onnxEngine.interrupt()
        phononEngine.interrupt()
        runCatching { localTts.stop() }
        onSpeakingChanged(false, "interrupted")
        onLog("Stopped speech playback.")
    }

    fun release() {
        edgeClient.interrupt()
        onnxEngine.release()
        phononEngine.release()
        runCatching {
            localTts.stop()
            localTts.shutdown()
        }
    }

    private fun sanitizeForSpeech(text: String): String {
        val normalizedName = text.replace(
            Regex("""\\bJ[\\s._-]*A[\\s._-]*R[\\s._-]*V[\\s._-]*I[\\s._-]*S\\.?\\b""", RegexOption.IGNORE_CASE),
            "Jarvis"
        )
        return normalizedName
            .replace(Regex("```[\\s\\S]*?```"), " code block omitted ")
            .replace(Regex("[*_\x60#>]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(12000)
    }}
