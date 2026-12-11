package dev.jarvis.screencast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject
import java.io.BufferedInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Full-duplex PCM transport between Android Telecom audio and the local Termux
 * JARVIS process. The Android Phone app owns the call UI; this service owns
 * microphone capture and downlink playback only while a Telecom call is active.
 */
class OwnerCallAudioService : Service() {
    companion object {
        const val ACTION_START = "dev.jarvis.screencast.owner.AUDIO_START"
        const val ACTION_STOP = "dev.jarvis.screencast.owner.AUDIO_STOP"
        private const val CHANNEL = "jarvis_call_audio"
        private const val NOTIFICATION_ID = 21344
        private const val RATE = 16000
        private const val FRAME_BYTES = 640

        fun start(context: Context, initialMessage: String) {
            val intent = Intent(context, OwnerCallAudioService::class.java).apply {
                action = ACTION_START
                putExtra("initial_message", initialMessage.take(1200))
            }
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, OwnerCallAudioService::class.java))
        }
    }

    private val running = AtomicBoolean(false)
    @Volatile private var socket: Socket? = null
    @Volatile private var initialMessage: String = ""
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var player: AudioTrack? = null
    @Volatile private var echoCanceler: AcousticEchoCanceler? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL, "JARVIS call audio", NotificationManager.IMPORTANCE_LOW
            ))
        }
        val notification = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
            else Notification.Builder(this)
        startForeground(NOTIFICATION_ID, notification
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle("J.A.R.V.I.S. call active")
            .setContentText("Local two-way voice connection")
            .setOngoing(true).build())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        initialMessage = intent?.getStringExtra("initial_message").orEmpty()
        if (running.compareAndSet(false, true)) {
            val greeting = initialMessage
            thread(name = "JarvisCallAudio", isDaemon = true) { runAudioSession(greeting) }
        }
        return START_NOT_STICKY
    }

    private fun readLine(input: BufferedInputStream, maxBytes: Int = 2048): String {
        val bytes = ArrayList<Byte>()
        while (bytes.size < maxBytes) {
            val value = input.read()
            if (value < 0 || value == 10) break
            if (value != 13) bytes.add(value.toByte())
        }
        return bytes.toByteArray().toString(Charsets.UTF_8)
    }

    private fun readExactly(input: BufferedInputStream, buffer: ByteArray): Boolean {
        var offset = 0
        while (offset < buffer.size && running.get()) {
            val count = input.read(buffer, offset, buffer.size - offset)
            if (count < 0) return false
            offset += count
        }
        return offset == buffer.size
    }

    private fun runAudioSession(greeting: String) {
        val callAtStart = JarvisConnectionService.activeConnection
        try {
            val token = JarvisConnectionService.audioToken(this)
            var connection: Socket? = null
            var socketOutput: java.io.OutputStream? = null
            var socketInput: BufferedInputStream? = null
            var lastError: Exception? = null
            for (attempt in 1..6) {
                val candidate = Socket()
                try {
                    candidate.tcpNoDelay = true
                    candidate.connect(InetSocketAddress("127.0.0.1", 21344), 8000)
                    candidate.soTimeout = 10000
                    val output = candidate.getOutputStream()
                    val hello = JSONObject().put("token", token).put("protocol", 1).put("initial_message", greeting).toString() + "\n"
                    output.write(hello.toByteArray(Charsets.UTF_8))
                    output.flush()
                    val input = BufferedInputStream(candidate.getInputStream())
                    val ackLine = readLine(input)
                    val response = JSONObject(ackLine)
                    if (!response.optBoolean("ok")) throw IllegalStateException(response.optString("error", "bridge rejected connection"))
                    connection = candidate
                    socket = candidate
                    socketOutput = output
                    socketInput = input
                    android.util.Log.i("JARVIS-CALL", "Bridge handshake succeeded on attempt $attempt/6")
                    break
                } catch (error: Exception) {
                    lastError = error
                    android.util.Log.w("JARVIS-CALL", "Bridge handshake attempt $attempt/6 failed: ${error.message}")
                    try { candidate.close() } catch (_: Exception) {}
                    if (attempt < 6) try { Thread.sleep(500L * attempt) } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw error
                    }
                }
            }
            val liveConnection = connection ?: throw IllegalStateException("Bridge handshake failed after six attempts", lastError)
            val liveOutput = socketOutput ?: throw IllegalStateException("Bridge output unavailable")
            val liveInput = socketInput ?: throw IllegalStateException("Bridge input unavailable")
            // The 8-second timeout is only for the handshake. Live audio is intentionally
            // idle while the user speaks or JARVIS processes a turn, so it must block
            // without a read deadline instead of disconnecting an otherwise healthy call.
            liveConnection.soTimeout = 0

            val minIn = AudioRecord.getMinBufferSize(
                RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            if (minIn <= 0) throw IllegalStateException("AudioRecord is unavailable: $minIn")
            // VOICE_COMMUNICATION can return an all-zero stream on some Android 10
            // vendor audio HALs (including tablets). Prefer VOICE_RECOGNITION for
            // speech input, verify real samples, then fall back to raw MIC capture.
            fun createRecorder(source: Int): AudioRecord {
                return AudioRecord(
                    source,
                    RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minIn, FRAME_BYTES * 8)
                )
            }
            fun probePeak(record: AudioRecord): Int {
                val probe = ShortArray(FRAME_BYTES / 2)
                var peak = 0
                repeat(8) {
                    val count = record.read(probe, 0, probe.size, AudioRecord.READ_BLOCKING)
                    if (count > 0) {
                        for (i in 0 until count) {
                            val magnitude = kotlin.math.abs(probe[i].toInt())
                            if (magnitude > peak) peak = magnitude
                        }
                    }
                }
                return peak
            }
            // Android 10 vendor audio HALs on some tablets return a zero-filled
            // VOICE_RECOGNITION stream during Telecom calls. Use the raw MIC source
            // directly; the bridge performs its own speech VAD and Needle STT.
            val sources = intArrayOf(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.DEFAULT,
                9 // UNPROCESSED
            )
            var selectedSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION
            var record: AudioRecord? = null
            var inputPeak = 0

            for (source in sources) {
                try {
                    val candidate = createRecorder(source)
                    if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                        candidate.startRecording()
                        val peak = probePeak(candidate)
                        android.util.Log.i("JARVIS-CALL", "Probing audio source=$source initial peak=$peak")
                        if (peak > 0) {
                            selectedSource = source
                            record = candidate
                            inputPeak = peak
                            break
                        } else {
                            if (record == null) {
                                selectedSource = source
                                record = candidate
                            } else {
                                try { candidate.stop() } catch (_: Exception) {}
                                try { candidate.release() } catch (_: Exception) {}
                            }
                        }
                    } else {
                        try { candidate.release() } catch (_: Exception) {}
                    }
                } catch (e: Exception) {
                    android.util.Log.w("JARVIS-CALL", "Audio source $source failed: ${e.message}")
                }
            }

            val finalRecord = record ?: throw IllegalStateException("Microphone could not be initialized across any audio source")
            if (finalRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                finalRecord.startRecording()
            }
            recorder = finalRecord
            record = finalRecord
            android.util.Log.i(
                "JARVIS-CALL",
                "Selected microphone source=$selectedSource initial peak=$inputPeak (PCM16)"
            )
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
            }

            val minOut = AudioTrack.getMinBufferSize(
                RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            if (minOut <= 0) throw IllegalStateException("AudioTrack is unavailable: $minOut")
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build())
                .setAudioFormat(AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build())
                .setBufferSizeInBytes(maxOf(minOut, FRAME_BYTES * 8))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            player = track
            if (track.state != AudioTrack.STATE_INITIALIZED) throw IllegalStateException("Call audio output could not be initialized")

            track.play()
            JarvisConnectionService.onAudioReady(callAtStart)
            android.util.Log.i("JARVIS-CALL", "Local full-duplex audio connected")

            // Half-duplex echo gate: the Android 10 tablet's vendor AEC may not
            // reliably remove speaker playback. Keep draining the mic but send
            // silence while JARVIS downlink speech is active.
            val downlinkSpeaking = AtomicBoolean(false)
            val lastDownlinkVoiceAt = AtomicLong(0L)
            val microphoneThread = thread(name = "JarvisCallMic", isDaemon = true) {
                val frame = ByteArray(FRAME_BYTES)
                var consecutiveReadErrors = 0
                while (running.get()) {
                    val activeRecorder = recorder ?: break
                    val count = try {
                        activeRecorder.read(frame, 0, frame.size, AudioRecord.READ_BLOCKING)
                    } catch (error: Exception) {
                        android.util.Log.w("JARVIS-CALL", "AudioRecord read exception: ${error.javaClass.simpleName}: ${error.message}")
                        AudioRecord.ERROR_INVALID_OPERATION
                    }
                    if (count <= 0) {
                        if (!running.get()) break
                        consecutiveReadErrors += 1
                        android.util.Log.w(
                            "JARVIS-CALL",
                            "AudioRecord.read returned $count (recovery $consecutiveReadErrors/4)"
                        )
                        if (consecutiveReadErrors >= 4) {
                            android.util.Log.e("JARVIS-CALL", "Microphone recovery exhausted; ending audio transport")
                            break
                        }
                        // ERROR_DEAD_OBJECT and transient vendor-HAL read failures can
                        // occur after a route transition. Recreate the recorder instead
                        // of tearing down an otherwise healthy Telecom call immediately.
                        try { activeRecorder.stop() } catch (_: Exception) {}
                        try { activeRecorder.release() } catch (_: Exception) {}
                        try { Thread.sleep(250L) } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            break
                        }
                        val replacement = try { createRecorder(MediaRecorder.AudioSource.MIC) }
                        catch (error: Exception) {
                            android.util.Log.w("JARVIS-CALL", "Microphone recreation failed: ${error.message}")
                            null
                        }
                        if (replacement == null || replacement.state != AudioRecord.STATE_INITIALIZED) {
                            try { replacement?.release() } catch (_: Exception) {}
                            continue
                        }
                        try {
                            replacement.startRecording()
                            recorder = replacement
                            record = replacement
                            consecutiveReadErrors = 0
                            android.util.Log.i("JARVIS-CALL", "Microphone recorder recovered after read failure")
                        } catch (error: Exception) {
                            try { replacement.release() } catch (_: Exception) {}
                            android.util.Log.w("JARVIS-CALL", "Recovered microphone could not start: ${error.message}")
                        }
                        continue
                    }
                    consecutiveReadErrors = 0
                    if (count < frame.size) java.util.Arrays.fill(frame, count, frame.size, 0.toByte())
                    if (downlinkSpeaking.get() &&
                        SystemClock.elapsedRealtime() - lastDownlinkVoiceAt.get() > 350L
                    ) {
                        downlinkSpeaking.set(false)
                    }
                    if (downlinkSpeaking.get()) {
                        java.util.Arrays.fill(frame, 0, frame.size, 0.toByte())
                    }
                    try {
                        liveOutput.write(frame)
                        liveOutput.flush()
                    } catch (error: Exception) {
                        android.util.Log.e("JARVIS-CALL", "Microphone socket write failed", error)
                        break
                    }
                }
                if (!running.get()) {
                    try { liveConnection.shutdownOutput() } catch (_: Exception) {}
                }
            }

            val downlink = ByteArray(FRAME_BYTES)
            while (running.get() && readExactly(liveInput, downlink)) {
                var peak = 0
                var sampleOffset = 0
                while (sampleOffset + 1 < downlink.size) {
                    val sample = ((downlink[sampleOffset + 1].toInt() shl 8) or
                        (downlink[sampleOffset].toInt() and 0xff)).toShort().toInt()
                    peak = maxOf(peak, kotlin.math.abs(sample))
                    sampleOffset += 2
                }
                val now = SystemClock.elapsedRealtime()
                if (peak >= 180) {
                    lastDownlinkVoiceAt.set(now)
                    downlinkSpeaking.set(true)
                } else if (downlinkSpeaking.get() && now - lastDownlinkVoiceAt.get() > 350L) {
                    downlinkSpeaking.set(false)
                }
                var offset = 0
                while (offset < downlink.size && running.get()) {
                    val written = track.write(downlink, offset, downlink.size - offset, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) break
                    offset += written
                }
            }
            running.set(false)
            try { microphoneThread.join(500) } catch (_: InterruptedException) {}
        } catch (error: Exception) {
            if (running.get()) {
                android.util.Log.e("JARVIS-CALL", "Call audio transport failed", error)
            }
        } finally {
            running.set(false)
            try { recorder?.stop() } catch (_: Exception) {}
            try { recorder?.release() } catch (_: Exception) {}
            recorder = null
            try { player?.pause() } catch (_: Exception) {}
            try { player?.flush() } catch (_: Exception) {}
            try { player?.release() } catch (_: Exception) {}
            player = null
            try { echoCanceler?.release() } catch (_: Exception) {}
            echoCanceler = null
            try { socket?.close() } catch (_: Exception) {}
            socket = null
            stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running.set(false)
        try { socket?.close() } catch (_: Exception) {}
        try { recorder?.stop() } catch (_: Exception) {}
        try { player?.pause() } catch (_: Exception) {}
        stopForeground(true)
        super.onDestroy()
    }
}
