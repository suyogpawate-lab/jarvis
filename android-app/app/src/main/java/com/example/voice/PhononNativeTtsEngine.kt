package com.example.voice

import android.content.Context
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Persistent, app-private Phonon worker. The native ARM64 executable is bundled by CI;
 * the Q8 checkpoint and selected voice are downloaded into filesDir on demand.
 */
internal class PhononNativeTtsEngine(
    context: Context,
    private val modelManager: TtsModelManager
) {
    private val app = context.applicationContext
    private val lock = Mutex()

    @Volatile private var process: Process? = null
    private var input: BufferedWriter? = null
    private var output: BufferedReader? = null
    private var workerVoice: String = ""
    private var warmedVoice: String = ""
    @Volatile private var player: MediaPlayer? = null

    suspend fun prewarm(voice: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            lock.withLock {
                val selected = normalizeVoice(voice)
                ensureWorker(selected)
                if (warmedVoice != selected) {
                    val wav = synthesize("JARVIS is ready.", selected)
                    wav.delete()
                    warmedVoice = selected
                }
                Unit
            }
        }
    }

    suspend fun speak(
        text: String,
        voice: String,
        speed: Float = 1.0f,
        pitch: Float = 1.0f,
        onPlaybackStarted: () -> Unit,
        onPlaybackFinished: () -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            lock.withLock {
                val selected = normalizeVoice(voice)
                ensureWorker(selected)
                val wav = synthesize(text, selected)
                try {
                    onPlaybackStarted()
                    playWav(wav, speed, pitch)
                } finally {
                    wav.delete()
                    onPlaybackFinished()
                }
            }
        }
    }

    private fun normalizeVoice(raw: String): String =
        raw.trim().lowercase().ifBlank { "edwin" }.also {
            require(modelManager.isKnownPhononVoice(it)) { "Unsupported Phonon voice: $it" }
        }

    private fun ensureWorker(voice: String) {
        if (process?.isAlive == true && workerVoice == voice) return
        stopWorker()

        val modelDir = modelManager.phononModelDir()
        require(
            File(modelDir, "config.json").isFile &&
                File(modelDir, "tokenizer.json").isFile &&
                File(modelDir, "model.q8.gguf").isFile
        ) {
            "Phonon checkpoint is incomplete (config, tokenizer, or Q8 weights missing). Re-download the Phonon pack."
        }
        if (voice != "default") {
            val voiceFile = File(modelDir, "voices/$voice.safetensors")
            require(voiceFile.isFile && voiceFile.length() >= 1_000L) {
                "Phonon voice '$voice' is missing or incomplete. Re-download the selected Phonon voice."
            }
        }

        val binary = File(app.filesDir, "phonon-worker/jarvis-phonon-worker")
        if (!binary.isFile || !binary.canExecute()) {
            binary.parentFile?.mkdirs()
            app.assets.open("phonon/jarvis-phonon-worker").use { source ->
                binary.outputStream().buffered().use { sink -> source.copyTo(sink) }
            }
            check(binary.setExecutable(true, true) || binary.canExecute()) {
                "Could not mark the bundled Phonon worker executable."
            }
        }

        val child = ProcessBuilder(
            binary.absolutePath,
            modelDir.absolutePath,
            voice,
            "q8"
        ).directory(modelDir).start()
        process = child
        input = BufferedWriter(OutputStreamWriter(child.outputStream, Charsets.UTF_8))
        output = BufferedReader(InputStreamReader(child.inputStream, Charsets.UTF_8))

        val readyLine = output?.readLine().orEmpty()
        val ready = runCatching { JSONObject(readyLine) }.getOrElse {
            stopWorker()
            error("Phonon worker did not report readiness: ${readyLine.take(300)}")
        }
        if (!ready.optBoolean("ready", false)) {
            stopWorker()
            error(ready.optString("error").ifBlank { "Phonon worker failed to initialize." })
        }
        val voices = ready.optJSONArray("voices")
        if (voices != null && (0 until voices.length()).none { voices.optString(it) == voice }) {
            stopWorker()
            error("Phonon worker did not load the selected voice '$voice'.")
        }
        workerVoice = voice
        Log.i(TAG, "Persistent Phonon worker is ready for voice $voice.")
    }

    private fun synthesize(text: String, voice: String): File {
        val child = process?.takeIf { it.isAlive } ?: error("Phonon worker is not running.")
        val destination = File(modelManager.phononModelDir(), "utterance-${UUID.randomUUID()}.wav")
        val request = JSONObject()
            .put("text", text.take(6000))
            .put("voice", voice)
            .put("output", destination.absolutePath)
            .put("stream", false)
        input?.apply {
            write(request.toString())
            newLine()
            flush()
        } ?: error("Phonon worker input is unavailable.")

        val line = output?.readLine().orEmpty()
        check(child.isAlive || line.isNotBlank()) { "Phonon worker exited during synthesis." }
        val response = runCatching { JSONObject(line) }.getOrElse {
            error("Invalid Phonon worker response: ${line.take(300)}")
        }
        check(response.optBoolean("ok", false) && destination.isFile && destination.length() > 44L) {
            response.optString("error").ifBlank { "Phonon returned no valid WAV audio." }
        }
        return destination
    }

    private suspend fun playWav(file: File, speed: Float, pitch: Float) = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine<Unit> { continuation ->
            val media = MediaPlayer()
            player = media
            try {
                media.setDataSource(file.absolutePath)
                media.setOnCompletionListener {
                    runCatching { it.release() }
                    if (player === it) player = null
                    if (continuation.isActive) continuation.resume(Unit)
                }
                media.setOnErrorListener { mp, what, extra ->
                    runCatching { mp.release() }
                    if (player === mp) player = null
                    if (continuation.isActive) {
                        continuation.resumeWithException(
                            IllegalStateException("Phonon WAV playback failed ($what/$extra).")
                        )
                    }
                    true
                }
                media.prepare()
                if (android.os.Build.VERSION.SDK_INT >= 23) {
                    media.playbackParams = PlaybackParams()
                        .setSpeed(speed.coerceIn(0.6f, 1.6f))
                        .setPitch(pitch.coerceIn(0.6f, 1.6f))
                }
                media.start()
                continuation.invokeOnCancellation {
                    runCatching { media.stop() }
                    runCatching { media.release() }
                    if (player === media) player = null
                }
            } catch (error: Throwable) {
                runCatching { media.release() }
                if (player === media) player = null
                if (continuation.isActive) continuation.resumeWithException(error)
            }
        }
    }

    fun interrupt() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        stopWorker()
    }

    fun release() = interrupt()

    private fun stopWorker() {
        runCatching { input?.close() }
        runCatching { output?.close() }
        input = null
        output = null
        runCatching { process?.destroyForcibly() }
        process = null
        workerVoice = ""
        warmedVoice = ""
    }

    companion object {
        private const val TAG = "JARVIS-PHONON"
    }
}
