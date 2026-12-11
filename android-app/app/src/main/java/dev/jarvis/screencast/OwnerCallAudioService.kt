package dev.jarvis.screencast

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.example.ai.JarvisProviderClient
import com.example.data.JarvisSettingsRepository
import com.example.data.ProviderSecretStore
import com.example.model.ChatMessage
import com.example.model.JarvisSettings
import com.example.voice.JarvisAudioRecorder
import com.example.voice.JarvisTtsController
import com.example.voice.TtsModelManager
import com.example.voice.WhistleNeedleSttEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * Standalone JARVIS call assistant.
 *
 * Audio remains inside Android: AudioRecord captures a speech turn,
 * Whistle/Needle transcribes locally (Groq Whisper is the fallback), the
 * configured native AI provider generates a response, and Android TTS speaks
 * it with VOICE_COMMUNICATION audio attributes. No Termux process, localhost
 * socket, or external PCM bridge is used.
 */
class OwnerCallAudioService : Service() {
    companion object {
        const val ACTION_START = "dev.jarvis.screencast.owner.AUDIO_START"
        const val ACTION_STOP = "dev.jarvis.screencast.owner.AUDIO_STOP"
        private const val CHANNEL = "jarvis_call_audio"
        private const val NOTIFICATION_ID = 21344

        fun start(context: Context, initialMessage: String) {
            val intent = Intent(context, OwnerCallAudioService::class.java).apply {
                action = ACTION_START
                putExtra("initial_message", initialMessage.take(1200))
            }
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, OwnerCallAudioService::class.java))
        }
    }

    private val running = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val recorder = JarvisAudioRecorder()
    private val providerClient = JarvisProviderClient()
    private val needle by lazy { WhistleNeedleSttEngine(applicationContext) }
    private val settingsRepo by lazy { JarvisSettingsRepository(applicationContext) }
    private val secretStore by lazy { ProviderSecretStore(applicationContext) }
    private val ttsController by lazy {
        JarvisTtsController(applicationContext, TtsModelManager(applicationContext)) { _, _ -> }
    }

    @Volatile private var conversationJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Preparing local voice assistant…"))


    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            running.set(false)
            recorder.requestStop()
            conversationJob?.cancel()
            stopSelf()
            return START_NOT_STICKY
        }

        val greeting = intent?.getStringExtra("initial_message").orEmpty()
        if (running.compareAndSet(false, true)) {
            conversationJob = scope.launch { runConversation(greeting) }
        }
        return START_NOT_STICKY
    }

    private suspend fun runConversation(initialMessage: String) {
        try {
            check(
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
            ) { "Microphone permission is required for a JARVIS call." }

            val initialSettings = settingsRepo.settingsFlow.first()
            JarvisConnectionService.onAudioReady(JarvisConnectionService.activeConnection)
            // Complete the selected JARVIS TTS warm-up before the first call utterance.
            // Launching this asynchronously allowed the greeting to race model loading.
            withContext(Dispatchers.IO) {
                ttsController.prewarmSelected(initialSettings) { message, warning ->
                    if (warning) android.util.Log.w("JARVIS-CALL-TTS", message)
                    else android.util.Log.i("JARVIS-CALL-TTS", message)
                }
            }
            val greeting = initialMessage.ifBlank {
                "Hello. Jarvis is ready. How can I help?"
            }
            speak(greeting, initialSettings)

            while (running.get() && coroutineContext.isActive) {
                updateNotification("Listening for your voice…")
                val recording = recorder.recordCommandWav(
                    maxDurationMs = 12_000L,
                    silenceStopMs = 850L
                ) { }

                if (recording.isFailure) {
                    val error = recording.exceptionOrNull()
                    val detail = error?.message.orEmpty()
                    if (detail.contains("too short", ignoreCase = true)) continue
                    if (!running.get()) break
                    android.util.Log.w("JARVIS-CALL", "Microphone capture: " + detail)
                    delay(300L)
                    continue
                }
                val wav = recording.getOrThrow()

                updateNotification("Transcribing locally…")
                val settings = settingsRepo.settingsFlow.first()
                val keys = secretStore.currentKeys()
                val localTranscript = needle.transcribe(wav)
                val transcriptResult = if (localTranscript.isSuccess) {
                    localTranscript
                } else {
                    android.util.Log.w(
                        "JARVIS-CALL",
                        "Whistle/Needle unavailable; trying Groq Whisper.",
                        localTranscript.exceptionOrNull()
                    )
                    providerClient.transcribeAudioWithGroqWhisper(
                        wavBytes = wav,
                        groqBaseUrl = settings.groqBaseUrl,
                        apiKeys = keys
                    )
                }
                val transcript = transcriptResult.getOrNull().orEmpty().trim()
                if (transcript.isBlank()) {
                    speak("I didn't catch that. Please say it again.", settings)
                    continue
                }

                updateNotification("Thinking…")
                val history = settingsRepo.chatHistoryFlow.first()
                val memories = settingsRepo.memoriesFlow.first()
                val aiResult = providerClient.streamChat(
                    settings = settings,
                    apiKeys = keys,
                    prompt = transcript,
                    recentMessages = history.takeLast(12),
                    memories = memories,
                    onPartialText = { }
                )
                val answer = aiResult.fold(
                    onSuccess = { result -> result.text.trim() },
                    onFailure = { error ->
                        android.util.Log.e("JARVIS-CALL", "AI request failed.", error)
                        "I couldn't reach the configured AI provider just now. Please try again."
                    }
                ).ifBlank {
                    "I'm sorry, I don't have a response for that."
                }

                val now = System.currentTimeMillis()
                val userMessage = ChatMessage(
                    id = "call_user_" + now + "_" + UUID.randomUUID(),
                    role = "user",
                    text = transcript,
                    timestampMs = now,
                    transport = "telecom-call"
                )
                val assistantMessage = ChatMessage(
                    id = "call_assistant_" + now + "_" + UUID.randomUUID(),
                    role = "assistant",
                    text = answer,
                    timestampMs = now + 1,
                    transport = "telecom-call"
                )
                settingsRepo.saveChatHistory(history + userMessage + assistantMessage)
                speak(answer.take(2600), settings)
            }
        } catch (error: Throwable) {
            if (running.get()) {
                android.util.Log.e("JARVIS-CALL", "Native call assistant stopped.", error)
                JarvisConnectionService.onAudioFailed(JarvisConnectionService.activeConnection)
                updateNotification(error.message ?: "Call assistant stopped")
            }
        } finally {
            running.set(false)
            stopSelf()
        }
    }

    private suspend fun speak(text: String, settings: JarvisSettings) {
        if (text.isBlank()) return
        ttsController.speak(
            text = text,
            settings = settings,
            onLog = { message, warning ->
                if (warning) android.util.Log.w("JARVIS-CALL-TTS", message)
                else android.util.Log.d("JARVIS-CALL-TTS", message)
            }
        )
        // Allow the speaker path and room acoustics to settle before reopening the microphone.
        delay(250L)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "JARVIS call audio", NotificationManager.IMPORTANCE_LOW).apply {
                description = "In-app local voice assistant for Android Telecom calls."
            }
        )
    }

    private fun buildNotification(message: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
        else Notification.Builder(this)
        return builder
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle("J.A.R.V.I.S. call active")
            .setContentText(message.take(120))
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(message: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(message))
    }

    override fun onDestroy() {
        running.set(false)
        recorder.requestStop()
        conversationJob?.cancel()
        runCatching { ttsController.release() }
        scope.cancel()
        super.onDestroy()
    }
}
