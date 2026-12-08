package dev.jarvis.screencast

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process screen-frame transport shared by MediaProjection and local vision consumers.
 * Frames are JPEG encoded by ScreenCastService and are never sent to a Termux TCP bridge.
 */
object ScreenFrameBus {
    private val mutableLatestFrame = MutableStateFlow<ByteArray?>(null)
    private val mutableFrames = MutableSharedFlow<ByteArray>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    val latestFrame: StateFlow<ByteArray?> = mutableLatestFrame.asStateFlow()
    val frames: SharedFlow<ByteArray> = mutableFrames.asSharedFlow()

    fun publish(jpeg: ByteArray) {
        if (jpeg.isEmpty()) return
        mutableLatestFrame.value = jpeg
        mutableFrames.tryEmit(jpeg)
    }

    fun clear() {
        mutableLatestFrame.value = null
    }
}
