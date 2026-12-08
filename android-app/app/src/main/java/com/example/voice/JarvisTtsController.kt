package com.example.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.example.model.JarvisSettings
import com.example.model.TtsProvider
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

data class NativeVoiceOption(
    val name: String,
    val label: String
)

/**
 * Unified 100% standalone JARVIS TTS controller supporting ALL 7 engines from
 * `suyogpawate-lab/jarvis/voice/tts_manager.py` plus instant offline Android TTS — ZERO Termux:
 *  - `EDGE_NEURAL`: Native WebSocket (`en-GB-RyanNeural`, `-20Hz`, `-6%`)
 *  - `KITTEN`: On-device ONNX Runtime (`KittenTTS 2 Pico`, 24kHz)
 *  - `KOKORO`: On-device ONNX Runtime (`Kokoro-82M INT8`, 54 voices, 24kHz)
 *  - `SHERPA`: On-device ONNX Runtime (`en_GB-alan-medium` / `en_US-bryce-medium`, 22.05kHz)
 *  - `PIPER`: On-device ONNX Runtime (Piper VITS UK/US neural voices, 22.05kHz)
 *  - `SAY`: On-device ONNX Runtime chunked ZIP-Say streaming pipeline
 *  - `PHONON`: Direct Phonon HTTP client (`edwin`, `toby`, `aldric`, …)
 *  - `ANDROID_NEURAL`: Built-in offline Android `TextToSpeech` (`en-GB`, pitch 0.85, rate 0.94)
 */
class JarvisTtsController(
    context: Context,
    val modelManager: TtsModelManager,
    private val onSpeakingChanged: (Boolean, String) -> Unit
) {
    private val edgeClient = EdgeNeuralTtsClient(context.applicationContext)
    private val onnxEngine = OnnxNeuralTtsEngine(modelManager)

    @Volatile
    private var localReady = false

    @Volatile
    private var preferredNativeVoiceName: String = ""

    private val localTts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        localReady = (status == TextToSpeech.SUCCESS)
        if (localReady) {
            applyJarvisVoiceProfile()
        }
    }

    fun setPreferredNativeVoice(voiceName: String) {
        preferredNativeVoiceName = voiceName
        if (localReady) {
            applyJarvisVoiceProfile()
        }
    }

    fun getAvailableEnglishVoices(): List<NativeVoiceOption> {
        if (!localReady) return emptyList()
        return runCatching {
            localTts.voices
                ?.filter { it.locale.language.equals("en", ignoreCase = true) && !it.isNetworkConnectionRequired }
                ?.sortedWith(
                    compareByDescending<Voice> { it.locale.country.equals("GB", ignoreCase = true) }
                        .thenByDescending { it.quality }
                        .thenBy { it.name }
                )
                ?.take(12)
                ?.map { v ->
                    val region = v.locale.country.ifBlank { "EN" }
                    val tag = if (v.quality >= Voice.QUALITY_HIGH) "HD" else "Std"
                    NativeVoiceOption(
                        name = v.name,
                        label = "$region · ${v.name.substringAfterLast('-')} ($tag)"
                    )
                }
                .orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun applyJarvisVoiceProfile() {
        runCatching {
            localTts.language = Locale.UK
            localTts.setPitch(0.85f)
            localTts.setSpeechRate(0.94f)

            val voices = localTts.voices.orEmpty()
            val chosen = if (preferredNativeVoiceName.isNotBlank()) {
                voices.firstOrNull { it.name == preferredNativeVoiceName }
            } else {
                voices.filter { it.locale.language == "en" && it.locale.country.equals("GB", ignoreCase = true) }
                    .sortedByDescending { v ->
                        val maleBonus = if (
                            v.name.contains("male", true) ||
                            v.name.contains("rjs", true) ||
                            v.name.contains("gbd", true) ||
                            v.name.contains("gbb", true)
                        ) 100 else 0
                        v.quality + maleBonus
                    }
                    .firstOrNull()
            }
            if (chosen != null) {
                localTts.voice = chosen
            }

            localTts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    onSpeakingChanged(true, "offline-en-GB")
                }

                override fun onDone(utteranceId: String?) {
                    onSpeakingChanged(false, "offline-en-GB")
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    onSpeakingChanged(false, "offline-en-GB")
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    onSpeakingChanged(false, "offline-en-GB")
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
        onnxEngine.setPlaybackParameters(settings.ttsSpeed, settings.ttsPitch)

        // Ensure ONNX pack is downloaded on-demand if needed
        if (provider.requiresOnnxPack) {
            val voiceHint = when (provider) {
                TtsProvider.SHERPA, TtsProvider.SAY -> settings.sherpaVoice
                TtsProvider.PIPER -> settings.piperVoice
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
                onnxEngine.speakKitten(
                    text = clean,
                    voiceId = voice,
                    speed = 0.88f,
                    onPlaybackStarted = { onSpeakingChanged(true, "kitten:$voice") },
                    onPlaybackFinished = { onSpeakingChanged(false, "kitten:$voice") }
                )
            }

            TtsProvider.KOKORO -> {
                val voice = settings.kokoroVoice.ifBlank { "am_eric" }
                onLog("Speaking locally via Kokoro-82M ONNX ($voice · 24kHz)", false)
                onnxEngine.speakKokoro(
                    text = clean,
                    voiceId = voice,
                    speed = 1.0f,
                    onPlaybackStarted = { onSpeakingChanged(true, "kokoro:$voice") },
                    onPlaybackFinished = { onSpeakingChanged(false, "kokoro:$voice") }
                )
            }

            TtsProvider.SHERPA -> {
                val voice = settings.sherpaVoice.ifBlank { "alan" }
                onLog("Speaking locally via Sherpa VITS ONNX ($voice · 22kHz)", false)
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
                onLog("Synthesizing via Phonon HTTP (${settings.phononBaseUrl} · $voice)", false)
                onnxEngine.speakPhononHttp(
                    text = clean,
                    baseUrl = settings.phononBaseUrl,
                    voice = voice,
                    onPlaybackStarted = { onSpeakingChanged(true, "phonon:$voice") },
                    onPlaybackFinished = { onSpeakingChanged(false, "phonon:$voice") }
                )
            }

            TtsProvider.ANDROID_NEURAL -> {
                speakLocal(clean, settings, onLog)
                Result.success(Unit)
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
        // If a non-Edge provider failed (e.g. Phonon server offline), try Edge Neural first, then offline Android TTS
        if (settings.ttsProvider != TtsProvider.EDGE_NEURAL) {
            val voice = settings.edgeVoiceName.ifBlank { EdgeNeuralTtsClient.DEFAULT_VOICE }
            onLog("Falling back to Edge Neural TTS ($voice)…", true)
            val edgeRes = edgeClient.speak(
                text = clean,
                voiceName = voice,
                pitch = edgePitch(settings.ttsPitch),
                rate = edgeRate(settings.ttsSpeed),
                onPlaybackStarted = { onSpeakingChanged(true, "edge:$voice") },
                onPlaybackFinished = { onSpeakingChanged(false, "edge:$voice") }
            )
            if (edgeRes.isSuccess) return
        }
        speakLocal(clean, settings, onLog)
    }

    private fun speakLocal(text: String, settings: JarvisSettings, onLog: (String, Boolean) -> Unit) {
        if (!localReady) {
            onLog("On-device Android TTS engine is still initializing.", true)
            onSpeakingChanged(false, "offline-not-ready")
            return
        }
        val activeName = runCatching { localTts.voice?.name }.getOrNull() ?: "en-GB"
        val pitch = (0.85f * settings.ttsPitch).coerceIn(0.5f, 2.0f)
        val rate = (0.94f * settings.ttsSpeed).coerceIn(0.5f, 2.0f)
        runCatching {
            localTts.setPitch(pitch)
            localTts.setSpeechRate(rate)
        }
        onLog("Speaking via offline Android voice ($activeName · pitch ${settings.ttsPitch}x / speed ${settings.ttsSpeed}x)", false)
        val utteranceId = "jarvis_${UUID.randomUUID()}"
        val status = localTts.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (status != TextToSpeech.SUCCESS) {
            onLog("Offline Android TTS speak() failed (code=$status).", true)
            onSpeakingChanged(false, "offline-error")
        }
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
        runCatching { localTts.stop() }
        onSpeakingChanged(false, "interrupted")
        onLog("Stopped speech playback.")
    }

    fun release() {
        edgeClient.interrupt()
        onnxEngine.release()
        runCatching {
            localTts.stop()
            localTts.shutdown()
        }
    }

    private fun sanitizeForSpeech(text: String): String {
        return text
            .replace(Regex("```[\\s\\S]*?```"), " code block omitted ")
            .replace(Regex("[*_`#>]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(1200)
    }
}
