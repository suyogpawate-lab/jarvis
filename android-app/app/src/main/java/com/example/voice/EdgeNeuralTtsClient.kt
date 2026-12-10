package com.example.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

data class EdgeVoiceOption(
    val id: String,
    val label: String
)

/**
 * Exact native Android port of suyogpawate-lab/jarvis `voice/tts.py` (Edge Neural TTS):
 *  - Default voice: `en-GB-RyanNeural`, pitch `-20Hz`, rate `-6%`
 *  - Synthesizes directly via Microsoft Edge Neural TTS WebSocket (NO Termux, NO Python, NO mpv!)
 *  - Plays MP3 output natively via Android MediaPlayer with instant generation-counter interrupt
 */
class EdgeNeuralTtsClient(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .build()

    private val generation = AtomicInteger(0)

    @Volatile
    private var activePlayer: MediaPlayer? = null

    @Volatile
    private var activeSocket: WebSocket? = null

    /**
     * Fetch the complete live Microsoft Edge Read Aloud voice list.
     * Edge voices are cloud-hosted; the selected ShortName is used directly for synthesis.
     */
    suspend fun fetchVoiceCatalog(): List<EdgeVoiceOption> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://speech.platform.bing.com/consumer/speech/synthesize/readaloud/voices/list?trustedclienttoken=$TRUSTED_CLIENT_TOKEN"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", EDGE_USER_AGENT)
                .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("Edge voice catalogue HTTP ${response.code}")
                val array = JSONArray(response.body?.string().orEmpty())
                buildList {
                    for (i in 0 until array.length()) {
                        val item = array.optJSONObject(i) ?: continue
                        val id = item.optString("ShortName").ifBlank { item.optString("Name") }
                        if (id.isBlank()) continue
                        val locale = item.optString("Locale")
                        val gender = item.optString("Gender")
                        val friendly = item.optString("FriendlyName").ifBlank { id }
                        add(EdgeVoiceOption(id, listOf(locale, gender, friendly).filter { it.isNotBlank() }.joinToString(" · ")))
                    }
                }.distinctBy { it.id }
                    .sortedWith(compareBy<EdgeVoiceOption> { !it.id.equals(DEFAULT_VOICE, true) }.thenBy { it.id })
            }
        }.getOrElse { emptyList() }
    }

    fun interrupt() {
        generation.incrementAndGet()
        runCatching { activeSocket?.cancel() }
        activeSocket = null
        val player = activePlayer
        activePlayer = null
        runCatching {
            if (player?.isPlaying == true) player.stop()
            player?.release()
        }
    }

    suspend fun prewarm(
        voiceName: String = DEFAULT_VOICE,
        pitch: String = DEFAULT_PITCH,
        rate: String = DEFAULT_RATE
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val myGen = generation.incrementAndGet()
        runCatching {
            val audio = withTimeout(11_000L) {
                synthesizeMp3("JARVIS is ready.", voiceName.ifBlank { DEFAULT_VOICE }, pitch, rate, myGen)
            }
            require(audio.isNotEmpty()) { "Edge Neural TTS warm-up returned empty audio." }
            // Deliberately discard the warm-up audio; this never speaks during startup.
        }
    }

    suspend fun speak(
        text: String,
        voiceName: String = DEFAULT_VOICE,
        pitch: String = DEFAULT_PITCH,
        rate: String = DEFAULT_RATE,
        onPlaybackStarted: () -> Unit,
        onPlaybackFinished: () -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val prepared = prepareText(text)
        if (prepared.isBlank()) return@withContext Result.success(Unit)

        val myGen = generation.incrementAndGet()
        val voice = voiceName.ifBlank { DEFAULT_VOICE }

        val mp3Bytes = runCatching {
            withTimeout(11_000L) {
                synthesizeMp3(prepared, voice, pitch, rate, myGen)
            }
        }.getOrElse { err ->
            return@withContext Result.failure(err)
        }

        if (generation.get() != myGen) {
            return@withContext Result.success(Unit)
        }
        if (mp3Bytes.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Edge Neural TTS returned empty audio."))
        }

        val tempFile = File(context.cacheDir, "jarvis_edge_${UUID.randomUUID()}.mp3")
        return@withContext try {
            tempFile.writeBytes(mp3Bytes)
            if (generation.get() != myGen) {
                Result.success(Unit)
            } else {
                playMp3Blocking(tempFile, myGen, onPlaybackStarted, onPlaybackFinished)
                Result.success(Unit)
            }
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    private suspend fun synthesizeMp3(
        text: String,
        voice: String,
        pitch: String,
        rate: String,
        myGen: Int
    ): ByteArray = suspendCancellableCoroutine { cont ->
        val connId = UUID.randomUUID().toString().replace("-", "")
        val gec = generateSecMsGec()
        val url = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1" +
            "?TrustedClientToken=$TRUSTED_CLIENT_TOKEN" +
            "&Sec-MS-GEC=$gec" +
            "&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION" +
            "&ConnectionId=$connId"

        val request = Request.Builder()
            .url(url)
            .header("Pragma", "no-cache")
            .header("Cache-Control", "no-cache")
            .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
            .header("User-Agent", EDGE_USER_AGENT)
            .header("Accept-Encoding", "gzip, deflate, br")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()

        val audioBuffer = ByteArrayOutputStream(32_768)

        val ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (generation.get() != myGen) {
                    webSocket.close(1000, "interrupted")
                    if (cont.isActive) cont.resume(ByteArray(0))
                    return
                }
                val ts = edgeTimestamp()
                val configMsg = "X-Timestamp:$ts\r\n" +
                    "Content-Type:application/json; charset=utf-8\r\n" +
                    "Path:speech.config\r\n\r\n" +
                    """{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"false","wordBoundaryEnabled":"false"},"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}"""
                webSocket.send(configMsg)

                val reqId = UUID.randomUUID().toString().replace("-", "")
                val voiceLocale = voice.substringBeforeLast("-").takeIf { it.matches(Regex("^[a-zA-Z]{2,3}-[a-zA-Z]{2,4}$")) } ?: "en-GB"
                val ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='$voiceLocale'>" +
                    "<voice name='${escapeXml(voice)}'>" +
                    "<prosody pitch='${escapeXml(pitch)}' rate='${escapeXml(rate)}' volume='+0%'>" +
                    escapeXml(text) +
                    "</prosody></voice></speak>"

                val ssmlMsg = "X-RequestId:$reqId\r\n" +
                    "Content-Type:application/ssml+xml\r\n" +
                    "X-Timestamp:${ts}Z\r\n" +
                    "Path:ssml\r\n\r\n" +
                    ssml
                webSocket.send(ssmlMsg)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (generation.get() != myGen) {
                    webSocket.close(1000, "interrupted")
                    return
                }
                val raw = bytes.toByteArray()
                if (raw.size > 2) {
                    val headerLen = ((raw[0].toInt() and 0xFF) shl 8) or (raw[1].toInt() and 0xFF)
                    val payloadOffset = 2 + headerLen
                    if (payloadOffset < raw.size) {
                        audioBuffer.write(raw, payloadOffset, raw.size - payloadOffset)
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, textMsg: String) {
                if (textMsg.contains("Path:turn.end")) {
                    webSocket.close(1000, "done")
                    activeSocket = null
                    if (cont.isActive) cont.resume(audioBuffer.toByteArray())
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                activeSocket = null
                if (cont.isActive) {
                    val code = response?.code
                    cont.resumeWith(
                        Result.failure(
                            IllegalStateException("Edge TTS failed${if (code != null) " (HTTP $code)" else ""}: ${t.message}")
                        )
                    )
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                activeSocket = null
                if (cont.isActive) {
                    cont.resume(audioBuffer.toByteArray())
                }
            }
        })

        activeSocket = ws
        cont.invokeOnCancellation {
            ws.cancel()
            activeSocket = null
        }
    }

    private suspend fun playMp3Blocking(
        file: File,
        myGen: Int,
        onPlaybackStarted: () -> Unit,
        onPlaybackFinished: () -> Unit
    ) = suspendCancellableCoroutine<Unit> { cont ->
        val player = MediaPlayer()
        activePlayer = player

        fun finish() {
            if (activePlayer === player) activePlayer = null
            runCatching { player.release() }
            onPlaybackFinished()
            if (cont.isActive) cont.resume(Unit)
        }

        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .build()
            )
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener { finish() }
            player.setOnErrorListener { _, _, _ ->
                finish()
                true
            }
            player.prepare()
            if (generation.get() != myGen) {
                finish()
                return@suspendCancellableCoroutine
            }
            onPlaybackStarted()
            player.start()
        } catch (e: Exception) {
            if (activePlayer === player) activePlayer = null
            runCatching { player.release() }
            onPlaybackFinished()
            if (cont.isActive) cont.resumeWith(Result.failure(e))
        }

        cont.invokeOnCancellation {
            runCatching {
                if (player.isPlaying) player.stop()
                player.release()
            }
            if (activePlayer === player) activePlayer = null
            onPlaybackFinished()
        }
    }

    /**
     * Exact `prepare_text()` + `strip_markdown()` from `voice/tts.py`.
     */
    private fun prepareText(raw: String): String {
        var text = raw
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("`([^`]*)`"), "$1")
            .replace(Regex("!\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
            .replace(Regex("\\[([^\\]]+)\\]\\([^)]*\\)"), "$1")
            .replace(Regex("(?m)^\\s{0,3}#{1,6}\\s*"), "")
            .replace(Regex("(?m)^\\s*[-*+\\u2022]\\s+"), "")
            .replace(Regex("(?m)^\\s*>\\s?"), "")
            .replace(Regex("[*#~`|^]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        text = text.replace(Regex(",\\s*(sir)\\b", RegexOption.IGNORE_CASE), " $1")
        return text.take(1200)
    }

    private fun escapeXml(input: String): String = input
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun generateSecMsGec(): String {
        var ticks = (System.currentTimeMillis() / 1000L) + 11_644_473_600L
        ticks -= (ticks % 300L)
        ticks *= 10_000_000L
        val strToHash = "${ticks}$TRUSTED_CLIENT_TOKEN"
        val digest = MessageDigest.getInstance("SHA-256").digest(strToHash.toByteArray(Charsets.US_ASCII))
        return digest.joinToString("") { "%02X".format(it) }
    }

    private fun edgeTimestamp(): String {
        val sdf = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date())
    }

    companion object {
        const val DEFAULT_VOICE = "en-GB-RyanNeural"
        const val DEFAULT_PITCH = "-20Hz"
        const val DEFAULT_RATE = "-6%"

        private const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
        private const val SEC_MS_GEC_VERSION = "1-130.0.2849.68"
        private const val EDGE_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36 Edg/130.0.0.0"

        val PRESET_VOICES = listOf(
            EdgeVoiceOption("en-GB-RyanNeural", "Ryan (UK · Default)"),
            EdgeVoiceOption("en-GB-ThomasNeural", "Thomas (UK)"),
            EdgeVoiceOption("en-GB-SoniaNeural", "Sonia (UK)"),
            EdgeVoiceOption("en-US-GuyNeural", "Guy (US)"),
            EdgeVoiceOption("en-US-AndrewNeural", "Andrew (US)"),
            EdgeVoiceOption("en-US-AriaNeural", "Aria (US)")
        )
    }
}
