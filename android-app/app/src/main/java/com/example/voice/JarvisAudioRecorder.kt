package com.example.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Captures 16 kHz, mono, 16-bit signed little-endian PCM audio matching the exact constants
 * in suyogpawate-lab/jarvis `voice/config.py`:
 *   SAMPLE_RATE = 16000, CHANNELS = 1, ENERGY_THRESHOLD = 350, COMMAND_TIMEOUT = 8
 */
class JarvisAudioRecorder {

    private val stopRequested = AtomicBoolean(false)

    fun requestStop() {
        stopRequested.set(true)
    }

    @SuppressLint("MissingPermission")
    suspend fun recordCommandWav(
        maxDurationMs: Long = COMMAND_TIMEOUT_MS,
        silenceStopMs: Long = SILENCE_STOP_MS,
        onRmsLevel: (Float) -> Unit
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        stopRequested.set(false)

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            return@withContext Result.failure(IllegalStateException("AudioRecord unavailable on this device ($minBuf)"))
        }

        val bufferSize = maxOf(minBuf * 2, SAMPLE_RATE / 5 * 2)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize
        )

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return@withContext Result.failure(IllegalStateException("Failed to initialize 16kHz AudioRecord"))
        }

        val pcmOut = ByteArrayOutputStream(SAMPLE_RATE * 2 * 4)
        val readShorts = ShortArray(1600) // 100ms chunks at 16kHz
        val startMs = System.currentTimeMillis()
        var speechDetected = false
        var lastVoiceMs = startMs

        try {
            recorder.startRecording()
            while (currentCoroutineContext().isActive && !stopRequested.get()) {
                val read = recorder.read(readShorts, 0, readShorts.size)
                if (read > 0) {
                    var sumSquares = 0.0
                    val byteBuf = ByteBuffer.allocate(read * 2).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until read) {
                        val sample = readShorts[i]
                        sumSquares += sample.toDouble() * sample.toDouble()
                        byteBuf.putShort(sample)
                    }
                    pcmOut.write(byteBuf.array())

                    val rms = sqrt(sumSquares / read)
                    val normalized = ((rms / 4500.0).coerceIn(0.0, 1.0)).toFloat()
                    onRmsLevel(normalized)

                    val now = System.currentTimeMillis()
                    if (rms >= ENERGY_THRESHOLD) {
                        speechDetected = true
                        lastVoiceMs = now
                    }
                    if (now - startMs >= maxDurationMs) break
                    if (speechDetected && now - lastVoiceMs >= silenceStopMs) break
                } else if (read < 0) {
                    break
                }
            }
        } catch (t: Throwable) {
            return@withContext Result.failure(t)
        } finally {
            onRmsLevel(0f)
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
        }

        val pcmBytes = pcmOut.toByteArray()
        if (pcmBytes.size < MIN_AUDIO_BYTES) {
            return@withContext Result.failure(IllegalStateException("Recording too short (<0.3s). Speak clearly and retry."))
        }
        Result.success(encodeWav(pcmBytes))
    }

    private fun encodeWav(pcmData: ByteArray): ByteArray {
        val totalDataLen = pcmData.size + 36
        val byteRate = SAMPLE_RATE * CHANNELS * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM chunk size
            putShort(1) // PCM format
            putShort(CHANNELS.toShort())
            putInt(SAMPLE_RATE)
            putInt(byteRate)
            putShort((CHANNELS * 2).toShort())
            putShort(16) // Bits per sample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmData.size)
        }.array()

        return ByteArray(header.size + pcmData.size).apply {
            System.arraycopy(header, 0, this, 0, header.size)
            System.arraycopy(pcmData, 0, this, header.size, pcmData.size)
        }
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val CHANNELS = 1
        const val ENERGY_THRESHOLD = 350.0
        const val COMMAND_TIMEOUT_MS = 8_000L
        const val SILENCE_STOP_MS = 1_350L
        private const val MIN_AUDIO_BYTES = SAMPLE_RATE * 2 / 3 // ~0.33s
    }
}
