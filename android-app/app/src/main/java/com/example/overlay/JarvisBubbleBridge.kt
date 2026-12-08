package com.example.overlay

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.model.JarvisPresenceState
import com.example.model.JarvisThemeId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Compact real-time snapshot mirrored from JARVIS core to the floating AssistiveTouch-style bubble.
 */
data class BubbleUiSnapshot(
    val themeId: JarvisThemeId = JarvisThemeId.EMERALD,
    val presenceState: JarvisPresenceState = JarvisPresenceState.STANDBY,
    val audioLevel: Float = 0f,
    val isListening: Boolean = false,
    val isSpeaking: Boolean = false,
    val isBusy: Boolean = false,
    val wakeWordActive: Boolean = false,
    val inVoiceConversation: Boolean = false,
    val conversationSecondsRemaining: Int = 0,
    val partialTranscript: String = "",
    val lastUserText: String = "",
    val lastReplyText: String = "",
    val providerBadge: String = "JARVIS"
)

/**
 * Process-wide reactive bridge between [com.example.viewmodel.JarvisViewModel] and [JarvisBubbleService].
 * Keeps the floating overlay bubble and full app 100% synchronized in real time.
 */
object JarvisBubbleBus {

    interface ActionDelegate {
        fun onBubbleToggleVoice()
        fun onBubbleInterruptTts()
        fun onBubbleSendCommand(command: String)
        fun onBubbleToggleWakeWord()
    }

    private val _snapshot = MutableStateFlow(BubbleUiSnapshot())
    val snapshot: StateFlow<BubbleUiSnapshot> = _snapshot.asStateFlow()

    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    @Volatile
    var actionDelegate: ActionDelegate? = null

    fun publishSnapshot(next: BubbleUiSnapshot) {
        _snapshot.value = next
    }

    fun updateSnapshot(transform: (BubbleUiSnapshot) -> BubbleUiSnapshot) {
        _snapshot.update(transform)
    }

    fun setServiceRunning(running: Boolean) {
        _isServiceRunning.value = running
    }

    fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun buildOverlayPermissionIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun startBubble(context: Context): Boolean {
        if (!canDrawOverlays(context)) return false
        val intent = Intent(context, JarvisBubbleService::class.java).apply {
            action = JarvisBubbleService.ACTION_START
        }
        ContextCompat.startForegroundService(context, intent)
        return true
    }

    fun stopBubble(context: Context) {
        val intent = Intent(context, JarvisBubbleService::class.java).apply {
            action = JarvisBubbleService.ACTION_STOP
        }
        context.stopService(intent)
        setServiceRunning(false)
    }
}
