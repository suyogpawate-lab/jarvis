package com.example.overlay

import android.Manifest
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.example.MainActivity
import com.example.R
import com.example.ai.JarvisProviderClient
import com.example.automation.AndroidAutomationExecutor
import com.example.automation.AutomationOutcome
import com.example.data.JarvisSettingsRepository
import com.example.data.ProviderSecretStore
import com.example.integrations.AppConnectorsEngine
import com.example.model.JarvisAiProvider
import com.example.model.JarvisPresenceState
import com.example.rag.LocalRagKnowledgeHub
import com.example.ui.theme.JarvisTheme
import com.example.voice.AndroidSpeechController
import com.example.voice.JarvisTtsController
import com.example.voice.TtsModelManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val TAG = "JarvisBubbleService"
private const val CHANNEL_ID = "jarvis_floating_bubble_channel"
private const val NOTIFICATION_ID = 4201

/**
 * Foreground overlay service providing an Apple AssistiveTouch-style floating JARVIS bubble
 * that displays over all other apps, magnetically snaps to left/right screen edges, dims
 * gently when idle, and expands into a compact JARVIS mini console.
 */
class JarvisBubbleService : Service() {

    private lateinit var windowManager: WindowManager
    private var rootContainer: FrameLayout? = null
    private var composeView: ComposeView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var overlayLifecycleOwner: OverlayLifecycleOwner? = null

    private val isExpandedState = mutableStateOf(false)
    private val isIdleDimmedState = mutableStateOf(false)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val idleDimRunnable = Runnable {
        if (!isExpandedState.value) {
            isIdleDimmedState.value = true
        }
    }

    private var lastCollapsedX: Int = 0
    private var lastCollapsedY: Int = 280
    private var edgeSnapAnimator: ValueAnimator? = null

    // Standalone fallback runner when MainActivity/ViewModel is not attached
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var fallbackSettingsRepo: JarvisSettingsRepository? = null
    private var fallbackSecretStore: ProviderSecretStore? = null
    private var fallbackProviderClient: JarvisProviderClient? = null
    private var fallbackAutomation: AndroidAutomationExecutor? = null
    private var fallbackRagHub: LocalRagKnowledgeHub? = null
    private var fallbackConnectors: AppConnectorsEngine? = null
    private var fallbackSpeech: AndroidSpeechController? = null
    private var fallbackTts: JarvisTtsController? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "SYSTEM_ALERT_WINDOW not granted; stopping bubble service")
            JarvisBubbleBus.setServiceRunning(false)
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (rootContainer == null) {
            attachOverlayWindow()
        }
        JarvisBubbleBus.setServiceRunning(true)
        scheduleIdleDim()
        return START_STICKY
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        edgeSnapAnimator?.cancel()
        detachOverlayWindow()
        runCatching { fallbackSpeech?.release() }
        runCatching { fallbackTts?.release() }
        serviceScope.cancel()
        JarvisBubbleBus.setServiceRunning(false)
        super.onDestroy()
    }

    private fun attachOverlayWindow() {
        val metrics = resources.displayMetrics
        val density = metrics.density
        val bubblePx = (62 * density).toInt()
        val marginPx = (10 * density).toInt()
        lastCollapsedX = (metrics.widthPixels - bubblePx - marginPx).coerceAtLeast(marginPx)
        lastCollapsedY = (metrics.heightPixels * 0.28f).toInt()

        val owner = OverlayLifecycleOwner().also {
            it.onCreate()
            it.onStart()
            it.onResume()
        }
        overlayLifecycleOwner = owner

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            COLLAPSED_FLAGS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = lastCollapsedX
            y = lastCollapsedY
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        layoutParams = params

        val container = BubbleTouchContainer(this).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
        }

        val cv = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val snap by JarvisBubbleBus.snapshot.collectAsState()
                val expanded = isExpandedState.value
                val idleDimmed = isIdleDimmedState.value

                JarvisTheme(themeId = snap.themeId) {
                    if (expanded) {
                        ExpandedJarvisMiniPanel(
                            snapshot = snap,
                            onCollapse = { setExpanded(false) },
                            onCloseBubble = { stopSelf() },
                            onOpenFullApp = { openMainApp() },
                            onToggleVoice = { handleVoiceToggle() },
                            onInterruptTts = { handleInterruptTts() },
                            onToggleWakeWord = { handleWakeWordToggle() },
                            onSendCommand = { cmd -> handleSendCommand(cmd) }
                        )
                    } else {
                        CollapsedAssistiveBubble(
                            snapshot = snap,
                            isIdleDimmed = idleDimmed
                        )
                    }
                }
            }
        }

        container.addView(cv)
        composeView = cv
        rootContainer = container

        try {
            windowManager.addView(container, params)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to attach JARVIS bubble window", e)
            stopSelf()
        }
    }

    private fun detachOverlayWindow() {
        val view = rootContainer
        rootContainer = null
        composeView = null
        if (view != null) {
            runCatching { windowManager.removeView(view) }
        }
        overlayLifecycleOwner?.let {
            it.onPause()
            it.onStop()
            it.onDestroy()
        }
        overlayLifecycleOwner = null
    }

    private fun setExpanded(expand: Boolean) {
        val container = rootContainer ?: return
        val params = layoutParams ?: return
        if (isExpandedState.value == expand) return

        edgeSnapAnimator?.cancel()
        isExpandedState.value = expand
        val metrics = resources.displayMetrics
        val density = metrics.density

        if (expand) {
            cancelIdleDim()
            isIdleDimmedState.value = false
            val panelWidthPx = (304 * density).toInt()
            params.flags = EXPANDED_FLAGS
            params.x = ((metrics.widthPixels - panelWidthPx) / 2).coerceAtLeast((8 * density).toInt())
            params.y = (metrics.heightPixels * 0.12f).toInt().coerceAtLeast((48 * density).toInt())
        } else {
            params.flags = COLLAPSED_FLAGS
            params.x = lastCollapsedX
            params.y = lastCollapsedY
            scheduleIdleDim()
        }

        runCatching { windowManager.updateViewLayout(container, params) }
    }

    private fun snapBubbleToNearestEdge() {
        val container = rootContainer ?: return
        val params = layoutParams ?: return
        val metrics = resources.displayMetrics
        val density = metrics.density
        val marginPx = (8 * density).toInt()
        val bubbleW = container.width.takeIf { it > 0 } ?: (62 * density).toInt()
        val bubbleH = container.height.takeIf { it > 0 } ?: (62 * density).toInt()

        val startX = params.x
        val centerX = startX + bubbleW / 2
        val targetX = if (centerX < metrics.widthPixels / 2) {
            marginPx
        } else {
            (metrics.widthPixels - bubbleW - marginPx).coerceAtLeast(marginPx)
        }

        val minY = (36 * density).toInt()
        val maxY = (metrics.heightPixels - bubbleH - (72 * density).toInt()).coerceAtLeast(minY)
        params.y = params.y.coerceIn(minY, maxY)
        lastCollapsedY = params.y
        lastCollapsedX = targetX

        edgeSnapAnimator?.cancel()
        edgeSnapAnimator = ValueAnimator.ofInt(startX, targetX).apply {
            duration = 280L
            interpolator = OvershootInterpolator(0.85f)
            addUpdateListener { anim ->
                if (!isExpandedState.value && rootContainer != null) {
                    params.x = anim.animatedValue as Int
                    runCatching { windowManager.updateViewLayout(container, params) }
                }
            }
            start()
        }
    }

    private fun scheduleIdleDim() {
        mainHandler.removeCallbacks(idleDimRunnable)
        mainHandler.postDelayed(idleDimRunnable, 4200L)
    }

    private fun cancelIdleDim() {
        mainHandler.removeCallbacks(idleDimRunnable)
    }

    private fun openMainApp() {
        setExpanded(false)
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivity(launchIntent)
    }

    // -------------------------------------------------------------------------
    // Command & Voice Dispatch (delegates to live JarvisViewModel, or runs standalone fallback)
    // -------------------------------------------------------------------------

    private fun handleVoiceToggle() {
        cancelIdleDim()
        isIdleDimmedState.value = false
        val delegate = JarvisBubbleBus.actionDelegate
        if (delegate != null) {
            delegate.onBubbleToggleVoice()
            return
        }
        runFallbackVoiceToggle()
    }

    private fun handleInterruptTts() {
        val delegate = JarvisBubbleBus.actionDelegate
        if (delegate != null) {
            delegate.onBubbleInterruptTts()
            return
        }
        fallbackTts?.interrupt { }
        JarvisBubbleBus.updateSnapshot {
            it.copy(isSpeaking = false, presenceState = JarvisPresenceState.STANDBY)
        }
    }

    private fun handleWakeWordToggle() {
        val delegate = JarvisBubbleBus.actionDelegate
        if (delegate != null) {
            delegate.onBubbleToggleWakeWord()
        } else {
            openMainApp()
        }
    }

    private fun handleSendCommand(command: String) {
        cancelIdleDim()
        val delegate = JarvisBubbleBus.actionDelegate
        if (delegate != null) {
            delegate.onBubbleSendCommand(command)
            return
        }
        runFallbackCommand(command)
    }

    private fun ensureFallbackEngines() {
        if (fallbackSettingsRepo == null) {
            fallbackSettingsRepo = JarvisSettingsRepository(applicationContext)
            fallbackSecretStore = ProviderSecretStore(applicationContext)
            fallbackProviderClient = JarvisProviderClient()
            fallbackAutomation = AndroidAutomationExecutor(applicationContext)
            fallbackRagHub = LocalRagKnowledgeHub(applicationContext)
            fallbackConnectors = AppConnectorsEngine(fallbackSecretStore!!)
            fallbackSpeech = AndroidSpeechController(applicationContext)
            val modelMgr = TtsModelManager(applicationContext)
            fallbackTts = JarvisTtsController(applicationContext, modelMgr) { speaking, _ ->
                JarvisBubbleBus.updateSnapshot {
                    it.copy(
                        isSpeaking = speaking,
                        presenceState = when {
                            speaking -> JarvisPresenceState.SPEAKING
                            it.isBusy -> JarvisPresenceState.THINKING
                            else -> JarvisPresenceState.STANDBY
                        }
                    )
                }
            }
        }
    }

    private fun runFallbackVoiceToggle() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            JarvisBubbleBus.updateSnapshot {
                it.copy(lastReplyText = "Enable Microphone permission in JARVIS to use voice from the bubble.")
            }
            openMainApp()
            return
        }
        ensureFallbackEngines()
        if (JarvisBubbleBus.snapshot.value.isListening) {
            fallbackSpeech?.stopListening()
            JarvisBubbleBus.updateSnapshot {
                it.copy(isListening = false, audioLevel = 0f, partialTranscript = "", presenceState = JarvisPresenceState.STANDBY)
            }
            return
        }
        fallbackTts?.interrupt { }
        JarvisBubbleBus.updateSnapshot {
            it.copy(isListening = true, presenceState = JarvisPresenceState.LISTENING, partialTranscript = "Listening…")
        }
        fallbackSpeech?.startListening(
            onRmsChanged = { lvl -> JarvisBubbleBus.updateSnapshot { it.copy(audioLevel = lvl) } },
            onPartial = { text -> JarvisBubbleBus.updateSnapshot { it.copy(partialTranscript = text) } },
            onResult = { transcript ->
                JarvisBubbleBus.updateSnapshot {
                    it.copy(isListening = false, audioLevel = 0f, partialTranscript = "")
                }
                if (transcript.isNotBlank()) runFallbackCommand(transcript)
            },
            onError = { err ->
                JarvisBubbleBus.updateSnapshot {
                    it.copy(
                        isListening = false,
                        audioLevel = 0f,
                        partialTranscript = "",
                        presenceState = JarvisPresenceState.STANDBY,
                        lastReplyText = err
                    )
                }
            }
        )
    }

    private fun runFallbackCommand(command: String) {
        ensureFallbackEngines()
        JarvisBubbleBus.updateSnapshot {
            it.copy(
                isBusy = true,
                presenceState = JarvisPresenceState.THINKING,
                lastUserText = command
            )
        }
        serviceScope.launch {
            val settings = fallbackSettingsRepo!!.settingsFlow.first()
            val keys = fallbackSecretStore!!.currentKeys()

            val reply = when (val autoOutcome = fallbackAutomation!!.tryHandle(command)) {
                is AutomationOutcome.Handled -> autoOutcome.reply
                is AutomationOutcome.ScheduleRequest -> autoOutcome.reply
                AutomationOutcome.ContactsPermissionRequired ->
                    "I need Contacts permission to look up that saved contact. Open JARVIS and enable Contacts permission, then ask me to call them again."
                AutomationOutcome.NotMatched -> {
                    val connectorRes = fallbackConnectors?.tryExecuteNaturalCommand(command)
                    if (connectorRes != null) {
                        connectorRes.fold(
                            onSuccess = { it.summary },
                            onFailure = { it.message ?: "Connector request failed." }
                        )
                    } else {
                        val hasConfiguredProvider = when (settings.aiProvider) {
                            JarvisAiProvider.GROQ -> keys.groqKeyCount > 0
                            JarvisAiProvider.LOCAL, JarvisAiProvider.OMNIROUTE -> true
                            JarvisAiProvider.CUSTOM -> settings.customBaseUrl.isNotBlank() && settings.customModel.isNotBlank()
                        }
                        val ragContext = fallbackRagHub?.buildRagPromptContext(command, maxHits = 3).orEmpty()
                        val effectivePrompt = if (ragContext.isNotBlank()) {
                            "$ragContext\n\nUser request:\n$command"
                        } else {
                            command
                        }
                        val primaryRes = if (hasConfiguredProvider) {
                            fallbackProviderClient!!.streamChat(
                                settings = settings,
                                apiKeys = keys,
                                prompt = effectivePrompt,
                                recentMessages = emptyList(),
                                memories = emptyList(),
                                onPartialText = { partial ->
                                    JarvisBubbleBus.updateSnapshot { it.copy(lastReplyText = partial) }
                                }
                            )
                        } else {
                            null
                        }
                        when {
                            primaryRes == null ->
                                "Add your AI provider key in JARVIS → Engine to enable AI replies."
                            primaryRes.isSuccess ->
                                primaryRes.getOrThrow().text
                            else ->
                                primaryRes.exceptionOrNull()?.message
                                    ?: "Couldn't reach AI provider. Check JARVIS → Engine settings."
                        }
                    }
                }
            }

            JarvisBubbleBus.updateSnapshot {
                it.copy(
                    isBusy = false,
                    presenceState = JarvisPresenceState.STANDBY,
                    lastReplyText = reply
                )
            }

            if (settings.autoSpeakReplies) {
                fallbackTts?.speak(text = reply, settings = settings) { _, _ -> }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Butter-smooth rawX/rawY touch container for Apple AssistiveTouch drag + snap
    // -------------------------------------------------------------------------

    private inner class BubbleTouchContainer(context: Context) : FrameLayout(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        private var downRawX = 0f
        private var downRawY = 0f
        private var startWinX = 0
        private var startWinY = 0
        private var isDragging = false
        private var longPressTriggered = false

        private val longPressRunnable = Runnable {
            if (!isDragging && !isExpandedState.value) {
                longPressTriggered = true
                handleVoiceToggle()
            }
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (isExpandedState.value) {
                if (ev.action == MotionEvent.ACTION_OUTSIDE) {
                    setExpanded(false)
                    return true
                }
                return false
            }
            // In collapsed mode, intercept all touches for jitter-free drag/tap/long-press
            return true
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (isExpandedState.value) {
                if (ev.action == MotionEvent.ACTION_OUTSIDE) {
                    setExpanded(false)
                    return true
                }
                return super.onTouchEvent(ev)
            }

            val params = this@JarvisBubbleService.layoutParams ?: return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelIdleDim()
                    isIdleDimmedState.value = false
                    edgeSnapAnimator?.cancel()
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startWinX = params.x
                    startWinY = params.y
                    isDragging = false
                    longPressTriggered = false
                    mainHandler.postDelayed(longPressRunnable, longPressTimeout)
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    if (isDragging) {
                        params.x = startWinX + dx.toInt()
                        params.y = startWinY + dy.toInt()
                        runCatching { windowManager.updateViewLayout(this, params) }
                    }
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (isDragging) {
                        snapBubbleToNearestEdge()
                        scheduleIdleDim()
                    } else if (!longPressTriggered && ev.actionMasked == MotionEvent.ACTION_UP) {
                        setExpanded(true)
                    } else {
                        scheduleIdleDim()
                    }
                    isDragging = false
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }
    }

    // -------------------------------------------------------------------------
    // Notification & Lifecycle Owner for Compose inside WindowManager
    // -------------------------------------------------------------------------

    private fun createNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.bubble_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.bubble_channel_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openPending = PendingIntent.getActivity(this, 10, openIntent, piFlags)

        val stopIntent = Intent(this, JarvisBubbleService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(this, 11, stopIntent, piFlags)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.bubble_notif_title))
            .setContentText(getString(R.string.bubble_notif_text))
            .setContentIntent(openPending)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "Hide Bubble", stopPending)
            .build()
    }

    private class OverlayLifecycleOwner : LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {
        private val lifecycleRegistry = LifecycleRegistry(this)
        private val savedStateController = SavedStateRegistryController.create(this)
        private val store = ViewModelStore()

        override val lifecycle: Lifecycle get() = lifecycleRegistry
        override val viewModelStore: ViewModelStore get() = store
        override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

        fun onCreate() {
            savedStateController.performAttach()
            savedStateController.performRestore(null)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        }

        fun onStart() = lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        fun onResume() = lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        fun onPause() = lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        fun onStop() = lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        fun onDestroy() {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            store.clear()
        }
    }

    companion object {
        const val ACTION_START = "com.example.overlay.ACTION_START_BUBBLE"
        const val ACTION_STOP = "com.example.overlay.ACTION_STOP_BUBBLE"

        private const val COLLAPSED_FLAGS =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        private const val EXPANDED_FLAGS =
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
    }
}
