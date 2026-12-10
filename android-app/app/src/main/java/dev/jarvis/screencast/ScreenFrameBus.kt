package dev.jarvis.screencast

import android.os.SystemClock
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process, RAM-only frame transport shared by MediaProjection and local
 * Mirage consumers. A timestamp prevents stale screenshots being treated as live.
 */
object ScreenFrameBus {
    private val mutableLatestFrame = MutableStateFlow<ByteArray?>(null)
    private val mutableFrames = MutableSharedFlow<ByteArray>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    @Volatile private var latestAtElapsedMs: Long = 0L

    val latestFrame: StateFlow<ByteArray?> = mutableLatestFrame.asStateFlow()
    val frames: SharedFlow<ByteArray> = mutableFrames.asSharedFlow()

    fun publish(jpeg: ByteArray) {
        if (jpeg.isEmpty()) return
        latestAtElapsedMs = SystemClock.elapsedRealtime()
        mutableLatestFrame.value = jpeg
        mutableFrames.tryEmit(jpeg)
    }

    fun latestFreshFrame(maxAgeMs: Long = 3_000L): ByteArray? {
        val frame = mutableLatestFrame.value ?: return null
        val capturedAt = latestAtElapsedMs
        if (capturedAt <= 0L || SystemClock.elapsedRealtime() - capturedAt > maxAgeMs) return null
        return frame
    }

    fun latestFrameAgeMs(): Long? {
        if (mutableLatestFrame.value == null || latestAtElapsedMs <= 0L) return null
        return (SystemClock.elapsedRealtime() - latestAtElapsedMs).coerceAtLeast(0L)
    }

    fun clear() {
        mutableLatestFrame.value = null
        latestAtElapsedMs = 0L
    }
}
