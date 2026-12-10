package com.example.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.openwakeword.OpenWakeWord
import java.util.Locale
import kotlin.math.ceil

/**
 * Exact voice lifecycle modes:
 *  - [OFF]: Microphone idle.
 *  - [WAKEWORD_STANDBY]: Continuously listening for "Hey Jarvis".
 *  - [CONVO_USER_SPEAKING]: Active conversation — user is actively talking (15s timeout paused/cleared).
 *  - [CONVO_TIMEOUT_WINDOW]: User stopped talking — 15s countdown running; user can still talk freely without wake word.
 *  - [CONVO_ASSISTANT_BUSY]: JARVIS is thinking or speaking — mic paused to prevent echo; 15s timeout starts once reply finishes.
 */
enum class VoiceSessionMode {
    OFF,
    WAKEWORD_STANDBY,
    CONVO_USER_SPEAKING,
    CONVO_TIMEOUT_WINDOW,
    CONVO_ASSISTANT_BUSY
}

/**
 * Native Android 10+ hands-free "Hey Jarvis" wake-word & 15-second natural conversation engine.
 *
 * Exact flow:
 *  1. Starts in [VoiceSessionMode.WAKEWORD_STANDBY] listening for "Hey Jarvis".
 *  2. OpenWakeWord detects the built-in Hey Jarvis phrase; JARVIS acknowledges, then Android SpeechRecognizer captures the command.
 *  3. While user is speaking -> [VoiceSessionMode.CONVO_USER_SPEAKING] (no timeout ticking).
 *  4. When user stops talking (and after JARVIS replies) -> [VoiceSessionMode.CONVO_TIMEOUT_WINDOW]
 *     starts a fresh 15-second timeout (`15..1`) where the user can keep talking freely without the wake word.
 *  5. If the user speaks again within those 15 seconds -> returns to [VoiceSessionMode.CONVO_USER_SPEAKING].
 *  6. When the 15-second timeout completes with no speech -> automatically returns to [VoiceSessionMode.WAKEWORD_STANDBY]
 *     (or [VoiceSessionMode.OFF] if wake word is disabled).
 */
class WakeWordEngine(
    private val context: Context,
    private val onWakeDetected: (inlineCommand: String?) -> Unit,
    private val onFollowUpCommand: (command: String) -> Unit,
    private val onSessionStateChanged: (mode: VoiceSessionMode, timeoutSecondsRemaining: Int) -> Unit,
    private val onConversationEnded: (byVoiceExit: Boolean) -> Unit,
    private val onRmsLevel: (Float) -> Unit,
    private val onPartialText: (String) -> Unit,
    private val onLog: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    @Volatile private var openWakeWord: OpenWakeWord? = null
    @Volatile private var wakeDetectorRunning = false
    @Volatile private var wakeDetectorGeneration = 0L

    @Volatile
    private var wakeStandbyEnabled = false

    @Volatile
    private var mode: VoiceSessionMode = VoiceSessionMode.OFF

    @Volatile
    private var timeoutDeadlineMs = 0L

    @Volatile
    private var wakeWord = "jarvis"

    @Volatile
    private var cycleGeneration = 0L

    private var lastPartialText = ""
    private var lastPartialHypotheses: List<String> = emptyList()
    private var heardSpeechWordsInCycle = false
    private var lastReportedMode: VoiceSessionMode? = null
    private var lastReportedSeconds = -1
    private var consecutiveErrors = 0
    private var lastErrorLogMs = 0L

    private val restartRunnable = Runnable {
        if (isMicListeningMode()) {
            beginCycle(recreateRecognizer = false)
        }
    }

    private val recreateAndRestartRunnable = Runnable {
        if (isMicListeningMode()) {
            beginCycle(recreateRecognizer = true)
        }
    }

    /**
     * Fast partial-wake trigger: if Android emits "Hey Jarvis" in onPartialResults and the user
     * pauses for 700ms without adding more words, trigger immediately instead of waiting 4s for onResults.
     */
    private val partialWakeTriggerRunnable = Runnable {
        if (mode == VoiceSessionMode.WAKEWORD_STANDBY && lastPartialHypotheses.isNotEmpty()) {
            val wakeHit = WakeWordFilter.findBestWakeHypothesis(lastPartialHypotheses, wakeWord)
            if (wakeHit != null) {
                val cleaned = WakeWordFilter.cleanWakePhrase(wakeHit, wakeWord)
                onLog("Fast wake-word trigger from live speech: \"$wakeHit\"")
                cycleGeneration++
                lastPartialText = ""
                lastPartialHypotheses = emptyList()
                mainHandler.removeCallbacks(watchdogRunnable)
                destroyRecognizer()
                onRmsLevel(0f)
                onPartialText("")
                enterAssistantBusy()
                if (cleaned.isNotBlank() && WakeWordFilter.isConversationExitPhrase(cleaned)) {
                    endConversationInternal(byVoiceExit = true)
                } else {
                    onWakeDetected(cleaned.ifBlank { null })
                }
            }
        }
    }

    private val watchdogRunnable = Runnable {
        if (!isMicListeningMode()) return@Runnable
        val capturedPartial = lastPartialText.trim()
        val capturedHyps = lastPartialHypotheses
        lastPartialText = ""
        lastPartialHypotheses = emptyList()

        if (mode == VoiceSessionMode.WAKEWORD_STANDBY) {
            val wakeHit = WakeWordFilter.findBestWakeHypothesis(capturedHyps, wakeWord)
            if (wakeHit != null) {
                destroyRecognizer()
                handleHypotheses(listOf(wakeHit))
                return@Runnable
            }
        } else if (capturedPartial.isNotEmpty()) {
            destroyRecognizer()
            handleHypotheses(listOf(capturedPartial))
            return@Runnable
        }

        beginCycle(recreateRecognizer = true)
    }

    private val timeoutTickRunnable = object : Runnable {
        override fun run() {
            if (mode != VoiceSessionMode.CONVO_TIMEOUT_WINDOW) {
                return
            }
            val remainingMs = timeoutDeadlineMs - System.currentTimeMillis()
            if (remainingMs <= 0L) {
                endConversationInternal(byVoiceExit = false)
            } else {
                val sec = ceil(remainingMs / 1000.0).toInt().coerceIn(1, 15)
                emitState(VoiceSessionMode.CONVO_TIMEOUT_WINDOW, sec)
                mainHandler.postDelayed(this, TICK_INTERVAL_MS)
            }
        }
    }

    fun isAvailable(): Boolean = SystemSpeechRecognizerFactory.isAvailable(context)

    fun isWakeEnabled(): Boolean = wakeStandbyEnabled

    fun isInConversation(): Boolean =
        mode == VoiceSessionMode.CONVO_USER_SPEAKING ||
            mode == VoiceSessionMode.CONVO_TIMEOUT_WINDOW ||
            mode == VoiceSessionMode.CONVO_ASSISTANT_BUSY

    /**
     * Enables continuous "Hey Jarvis" wake-word standby listening.
     */
    fun startWakeStandby(wakePhrase: String = "jarvis") {
        wakeWord = "jarvis"
        if (!isAvailable()) {
            onLog("OpenWakeWord standby unavailable: Android speech recognition service is required for command capture.")
            return
        }
        if (wakePhrase.trim().isNotEmpty() && !wakePhrase.trim().equals("jarvis", ignoreCase = true)) {
            onLog("This build uses the OpenWakeWord Hey Jarvis model; the custom wake phrase setting is ignored.")
        }
        wakeStandbyEnabled = true
        consecutiveErrors = 0
        onLog("OpenWakeWord standby active (say \"Hey Jarvis\" to start a conversation · 15s idle timeout)")
        mainHandler.post {
            if (!isInConversation()) {
                mode = VoiceSessionMode.WAKEWORD_STANDBY
                emitState(VoiceSessionMode.WAKEWORD_STANDBY, 0)
                startOpenWakeWord()
            }
        }
    }

    /**
     * Starts the 15-second idle timeout window after the user stops talking (or after JARVIS replies).
     * The user can keep speaking freely during those 15 seconds; once 15s elapses with no speech,
     * JARVIS automatically returns to [VoiceSessionMode.WAKEWORD_STANDBY] (or [VoiceSessionMode.OFF]).
     */
    fun startPostTurnTimeoutWindow(durationMs: Long = CONVERSATION_TIMEOUT_MS) {
        if (!isAvailable()) {
            onLog("Cannot open 15s conversation window: SpeechRecognizer unavailable.")
            return
        }
        val windowMs = durationMs.coerceIn(5_000L, 30_000L)
        consecutiveErrors = 0
        mainHandler.post {
            stopOpenWakeWord()
            destroyRecognizer()
            mode = VoiceSessionMode.CONVO_TIMEOUT_WINDOW
            timeoutDeadlineMs = System.currentTimeMillis() + windowMs
            mainHandler.removeCallbacks(timeoutTickRunnable)
            emitState(VoiceSessionMode.CONVO_TIMEOUT_WINDOW, (windowMs / 1000L).toInt())
            mainHandler.postDelayed(timeoutTickRunnable, TICK_INTERVAL_MS)
            onLog("Conversation open — 15s timeout started (speak freely, or wait 15s to return to wakeword)")
            scheduleRestart(POST_TTS_SETTLE_MS, recreate = false)
        }
    }

    /**
     * Pauses the microphone cleanly while JARVIS is thinking or speaking (zero echo/self-trigger).
     */
    fun enterAssistantBusy() {
        cycleGeneration++
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.removeCallbacks(recreateAndRestartRunnable)
        mainHandler.removeCallbacks(partialWakeTriggerRunnable)
        mainHandler.removeCallbacks(watchdogRunnable)
        mainHandler.removeCallbacks(timeoutTickRunnable)
        mode = VoiceSessionMode.CONVO_ASSISTANT_BUSY
        mainHandler.post {
            stopOpenWakeWord()
            destroyRecognizer()
            emitState(VoiceSessionMode.CONVO_ASSISTANT_BUSY, 0)
            onRmsLevel(0f)
        }
    }

    /**
     * Pauses mic temporarily for manual push-to-talk without losing wake-word enabled flag.
     */
    fun pauseForExternalMic() {
        cycleGeneration++
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.removeCallbacks(recreateAndRestartRunnable)
        mainHandler.removeCallbacks(partialWakeTriggerRunnable)
        mainHandler.removeCallbacks(watchdogRunnable)
        mainHandler.removeCallbacks(timeoutTickRunnable)
        mainHandler.post {
            stopOpenWakeWord()
            destroyRecognizer()
            onRmsLevel(0f)
        }
    }

    /**
     * Returns cleanly to wake-word standby if wake word is enabled, or OFF if disabled.
     */
    fun returnToWakeStandby() {
        mainHandler.post {
            endConversationInternal(byVoiceExit = false, silent = true)
        }
    }

    /**
     * Ends active conversation early (tap stop or voice exit phrase) and drops back to wake-word standby.
     */
    fun endConversation(byVoiceExit: Boolean = false) {
        mainHandler.post {
            endConversationInternal(byVoiceExit = byVoiceExit, silent = false)
        }
    }

    /**
     * Stops wake-word standby AND any active conversation completely.
     */
    fun stopAll() {
        wakeStandbyEnabled = false
        mode = VoiceSessionMode.OFF
        timeoutDeadlineMs = 0L
        cycleGeneration++
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.removeCallbacks(recreateAndRestartRunnable)
        mainHandler.removeCallbacks(partialWakeTriggerRunnable)
        mainHandler.removeCallbacks(watchdogRunnable)
        mainHandler.removeCallbacks(timeoutTickRunnable)
        mainHandler.post {
            stopOpenWakeWord(release = true)
            destroyRecognizer()
            emitState(VoiceSessionMode.OFF, 0)
            onRmsLevel(0f)
            onPartialText("")
        }
    }

    private fun isMicListeningMode(): Boolean =
        mode == VoiceSessionMode.WAKEWORD_STANDBY ||
            mode == VoiceSessionMode.CONVO_USER_SPEAKING ||
            mode == VoiceSessionMode.CONVO_TIMEOUT_WINDOW

    private fun endConversationInternal(byVoiceExit: Boolean, silent: Boolean = false) {
        val wasInConvo = isInConversation()
        timeoutDeadlineMs = 0L
        cycleGeneration++
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.removeCallbacks(recreateAndRestartRunnable)
        mainHandler.removeCallbacks(partialWakeTriggerRunnable)
        mainHandler.removeCallbacks(watchdogRunnable)
        mainHandler.removeCallbacks(timeoutTickRunnable)
        onPartialText("")
        onRmsLevel(0f)

        if (wakeStandbyEnabled) {
            mode = VoiceSessionMode.WAKEWORD_STANDBY
            emitState(VoiceSessionMode.WAKEWORD_STANDBY, 0)
            if (wasInConvo && !silent) {
                onLog(
                    if (byVoiceExit) "Conversation ended — returned to wake-word standby."
                    else "15s timeout finished — returned to wake-word standby (\"Hey $wakeWord\")."
                )
                onConversationEnded(byVoiceExit)
            }
            startOpenWakeWord()
        } else {
            mode = VoiceSessionMode.OFF
            stopOpenWakeWord(release = true)
            destroyRecognizer()
            emitState(VoiceSessionMode.OFF, 0)
            if (wasInConvo && !silent) {
                onLog(
                    if (byVoiceExit) "Conversation ended by user."
                    else "15s conversation timeout finished — returning to standby."
                )
                onConversationEnded(byVoiceExit)
            }
        }
    }

    private fun startOpenWakeWord() {
        if (!wakeStandbyEnabled || mode != VoiceSessionMode.WAKEWORD_STANDBY || wakeDetectorRunning) return
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.removeCallbacks(recreateAndRestartRunnable)
        mainHandler.removeCallbacks(partialWakeTriggerRunnable)
        mainHandler.removeCallbacks(watchdogRunnable)
        destroyRecognizer()

        val detector = openWakeWord ?: runCatching {
            OpenWakeWord.Builder(context)
                .setModel(OpenWakeWord.BuiltInModel.HEY_JARVIS)
                .setThreshold(0.52f)
                .setDebounceMs(2_000L)
                .build()
        }.onFailure { error ->
            onLog("Could not initialize OpenWakeWord: ${error.message ?: error.javaClass.simpleName}")
        }.getOrNull() ?: return

        openWakeWord = detector
        val generation = ++wakeDetectorGeneration
        wakeDetectorRunning = true
        runCatching {
            detector.start(
                { score ->
                    if (generation != wakeDetectorGeneration ||
                        !wakeStandbyEnabled ||
                        mode != VoiceSessionMode.WAKEWORD_STANDBY
                    ) return@start

                    wakeDetectorGeneration++
                    wakeDetectorRunning = false
                    runCatching { detector.stop() }
                    onLog("OpenWakeWord detected Hey Jarvis (confidence ${"%.2f".format(Locale.US, score)}).")
                    onRmsLevel(0f)
                    onPartialText("")
                    mode = VoiceSessionMode.CONVO_ASSISTANT_BUSY
                    emitState(VoiceSessionMode.CONVO_ASSISTANT_BUSY, 0)
                    onWakeDetected(null)
                },
                { error ->
                    wakeDetectorRunning = false
                    onLog("OpenWakeWord processing failed: ${error.message ?: error.javaClass.simpleName}")
                }
            )
            onLog("OpenWakeWord listener started; waiting for Hey Jarvis.")
        }.onFailure { error ->
            wakeDetectorRunning = false
            onLog("OpenWakeWord could not start: ${error.message ?: error.javaClass.simpleName}")
        }
    }

    private fun stopOpenWakeWord(release: Boolean = false) {
        wakeDetectorGeneration++
        wakeDetectorRunning = false
        val detector = openWakeWord ?: return
        runCatching { detector.stop() }
        if (release) {
            runCatching { detector.release() }
            if (openWakeWord === detector) openWakeWord = null
        }
    }

    private fun beginCycle(recreateRecognizer: Boolean) {
        if (!isMicListeningMode()) return
        if (mode == VoiceSessionMode.WAKEWORD_STANDBY) {
            startOpenWakeWord()
            return
        }
        val gen = ++cycleGeneration
        lastPartialText = ""
        lastPartialHypotheses = emptyList()
        heardSpeechWordsInCycle = false
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.removeCallbacks(recreateAndRestartRunnable)
        mainHandler.removeCallbacks(partialWakeTriggerRunnable)
        mainHandler.removeCallbacks(watchdogRunnable)

        if (recreateRecognizer || recognizer == null) {
            destroyRecognizer()
            val created = runCatching { SystemSpeechRecognizerFactory.create(context) }.getOrNull()
            if (created == null) {
                onLog("SpeechRecognizer unavailable — retrying…")
                scheduleRestart(1_500L, recreate = true)
                return
            }
            recognizer = created
        }

        val sr = recognizer ?: return
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (gen != cycleGeneration) return
                consecutiveErrors = 0
                armWatchdog(12_000L)
            }

            override fun onBeginningOfSpeech() {
                if (gen != cycleGeneration) return
                if (mode == VoiceSessionMode.CONVO_TIMEOUT_WINDOW) {
                    // User started talking within the 15s window -> pause/clear countdown while they speak!
                    mainHandler.removeCallbacks(timeoutTickRunnable)
                    mode = VoiceSessionMode.CONVO_USER_SPEAKING
                    emitState(VoiceSessionMode.CONVO_USER_SPEAKING, 0)
                }
                armWatchdog(16_000L)
            }

            override fun onRmsChanged(rmsdB: Float) {
                if (gen != cycleGeneration) return
                val level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                if (mode == VoiceSessionMode.CONVO_USER_SPEAKING || mode == VoiceSessionMode.CONVO_TIMEOUT_WINDOW) {
                    onRmsLevel(level)
                } else if (level > 0.2f) {
                    onRmsLevel(level * 0.35f)
                }
            }

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                if (gen != cycleGeneration) return
                onRmsLevel(0f)
                // User just stopped talking -> if results don't arrive quickly, recover fast
                armWatchdog(3_500L)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (gen != cycleGeneration) return
                val partials = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    .orEmpty()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                val bestPartial = partials.firstOrNull().orEmpty()
                if (bestPartial.isNotEmpty()) {
                    lastPartialText = bestPartial
                    lastPartialHypotheses = partials
                    heardSpeechWordsInCycle = true

                    when (mode) {
                        VoiceSessionMode.CONVO_TIMEOUT_WINDOW -> {
                            // User started speaking during 15s timeout -> stop countdown while they talk
                            mainHandler.removeCallbacks(timeoutTickRunnable)
                            mode = VoiceSessionMode.CONVO_USER_SPEAKING
                            emitState(VoiceSessionMode.CONVO_USER_SPEAKING, 0)
                            onPartialText(bestPartial)
                        }

                        VoiceSessionMode.CONVO_USER_SPEAKING -> {
                            onPartialText(bestPartial)
                        }

                        VoiceSessionMode.WAKEWORD_STANDBY -> {
                            if (WakeWordFilter.findBestWakeHypothesis(partials, wakeWord) != null) {
                                onPartialText(bestPartial)
                                // Fast debounce: triggers cleanly 750ms after user stops saying "Hey Jarvis ..."
                                mainHandler.removeCallbacks(partialWakeTriggerRunnable)
                                mainHandler.postDelayed(partialWakeTriggerRunnable, PARTIAL_WAKE_DEBOUNCE_MS)
                            }
                        }

                        else -> Unit
                    }
                }
            }

            override fun onResults(results: Bundle?) {
                if (gen != cycleGeneration) return
                mainHandler.removeCallbacks(watchdogRunnable)
                mainHandler.removeCallbacks(partialWakeTriggerRunnable)
                onRmsLevel(0f)
                onPartialText("")

                val hypotheses = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    .orEmpty()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }

                val effective = when {
                    hypotheses.isNotEmpty() -> hypotheses
                    lastPartialHypotheses.isNotEmpty() -> lastPartialHypotheses
                    lastPartialText.isNotBlank() -> listOf(lastPartialText.trim())
                    else -> emptyList()
                }
                lastPartialText = ""
                lastPartialHypotheses = emptyList()

                if (effective.isNotEmpty()) {
                    handleHypotheses(effective)
                } else {
                    onSpeechStoppedWithoutCommand()
                }
            }

            override fun onError(error: Int) {
                if (gen != cycleGeneration) return
                mainHandler.removeCallbacks(watchdogRunnable)
                mainHandler.removeCallbacks(partialWakeTriggerRunnable)
                onRmsLevel(0f)
                onPartialText("")

                // Salvage live partial speech if recognizer fired NO_MATCH / TIMEOUT after hearing words
                val salvagedHyps = lastPartialHypotheses
                val salvagedText = lastPartialText.trim()
                lastPartialText = ""
                lastPartialHypotheses = emptyList()

                if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                    if (mode == VoiceSessionMode.WAKEWORD_STANDBY) {
                        val wakeHit = WakeWordFilter.findBestWakeHypothesis(salvagedHyps, wakeWord)
                        if (wakeHit != null) {
                            handleHypotheses(listOf(wakeHit))
                            return
                        }
                    } else if (salvagedText.isNotEmpty()) {
                        handleHypotheses(listOf(salvagedText))
                        return
                    }
                    onSpeechStoppedWithoutCommand()
                    return
                }

                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    onLog("Wake-word stopped: microphone permission not granted.")
                    stopAll()
                    return
                }

                consecutiveErrors++
                val needsRecreate = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                    error == SpeechRecognizer.ERROR_CLIENT ||
                    error == SpeechRecognizer.ERROR_AUDIO ||
                    consecutiveErrors >= 3

                val delayMs = when (error) {
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 700L
                    SpeechRecognizer.ERROR_CLIENT -> 450L
                    SpeechRecognizer.ERROR_AUDIO -> 900L
                    else -> (450L * consecutiveErrors.coerceAtMost(4))
                }

                val now = System.currentTimeMillis()
                if (now - lastErrorLogMs > 6_000L) {
                    lastErrorLogMs = now
                    onLog("Speech recognizer recovering from error #$error (retry in ${delayMs}ms)")
                }

                if (mode == VoiceSessionMode.CONVO_USER_SPEAKING) {
                    // User stopped talking -> begin fresh 15s timeout while recovering mic
                    beginFreshTimeoutWindowOnly()
                }
                scheduleRestart(delayMs, recreate = needsRecreate)
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val langTag = preferredEnglishLocaleTag()
        val inConvo = mode == VoiceSessionMode.CONVO_USER_SPEAKING || mode == VoiceSessionMode.CONVO_TIMEOUT_WINDOW
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(
                RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (inConvo) 1_500L else 950L
            )
            putExtra(
                RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (inConvo) 1_200L else 800L
            )
            putExtra(
                RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS,
                if (inConvo) 2_500L else 1_200L
            )
        }

        runCatching {
            sr.startListening(intent)
            armWatchdog(10_000L)
        }.onFailure { err ->
            onLog("SpeechRecognizer start failed (${err.message ?: "unknown"}) — recreating…")
            scheduleRestart(900L, recreate = true)
        }
    }

    /**
     * Called when speech ends (or Android's internal 4-6s silence window expires) without a command.
     * - If user was speaking in convo -> starts the fresh 15-second idle timeout right now!
     * - If already inside the 15-second timeout -> seamlessly keeps listening until the full 15s finishes!
     * - If in wake-word standby -> restarts standby listening immediately.
     */
    private fun onSpeechStoppedWithoutCommand() {
        when (mode) {
            VoiceSessionMode.CONVO_USER_SPEAKING -> {
                if (heardSpeechWordsInCycle || timeoutDeadlineMs <= 0L) {
                    beginFreshTimeoutWindowOnly()
                    scheduleRestart(220L, recreate = false)
                } else {
                    resumeExistingTimeoutWindow()
                }
            }
            VoiceSessionMode.CONVO_TIMEOUT_WINDOW -> {
                if (System.currentTimeMillis() >= timeoutDeadlineMs) {
                    endConversationInternal(byVoiceExit = false)
                } else {
                    scheduleRestart(200L, recreate = false)
                }
            }
            VoiceSessionMode.WAKEWORD_STANDBY -> {
                startOpenWakeWord()
            }
            else -> Unit
        }
    }

    private fun resumeExistingTimeoutWindow() {
        val remainingMs = timeoutDeadlineMs - System.currentTimeMillis()
        if (remainingMs <= 0L) {
            endConversationInternal(byVoiceExit = false)
            return
        }
        mode = VoiceSessionMode.CONVO_TIMEOUT_WINDOW
        val sec = ceil(remainingMs / 1000.0).toInt().coerceIn(1, 15)
        mainHandler.removeCallbacks(timeoutTickRunnable)
        emitState(VoiceSessionMode.CONVO_TIMEOUT_WINDOW, sec)
        mainHandler.postDelayed(timeoutTickRunnable, TICK_INTERVAL_MS)
        scheduleRestart(200L, recreate = false)
    }

    private fun beginFreshTimeoutWindowOnly() {
        mode = VoiceSessionMode.CONVO_TIMEOUT_WINDOW
        timeoutDeadlineMs = System.currentTimeMillis() + CONVERSATION_TIMEOUT_MS
        mainHandler.removeCallbacks(timeoutTickRunnable)
        emitState(VoiceSessionMode.CONVO_TIMEOUT_WINDOW, (CONVERSATION_TIMEOUT_MS / 1000L).toInt())
        mainHandler.postDelayed(timeoutTickRunnable, TICK_INTERVAL_MS)
    }

    private fun handleHypotheses(hypotheses: List<String>) {
        // 1. Check ALL N-best hypotheses for wake word first
        val wakeHit = WakeWordFilter.findBestWakeHypothesis(hypotheses, wakeWord)
        if (wakeHit != null) {
            val cleaned = WakeWordFilter.cleanWakePhrase(wakeHit, wakeWord)
            enterAssistantBusy()
            if (cleaned.isNotBlank() && WakeWordFilter.isConversationExitPhrase(cleaned)) {
                endConversationInternal(byVoiceExit = true)
                return
            }
            onWakeDetected(cleaned.ifBlank { null })
            return
        }

        // 2. If inside active conversation (speaking or within 15s timeout), process directly as follow-up!
        if (mode == VoiceSessionMode.CONVO_USER_SPEAKING || mode == VoiceSessionMode.CONVO_TIMEOUT_WINDOW) {
            val best = hypotheses.first()
            if (WakeWordFilter.isConversationExitPhrase(best)) {
                endConversationInternal(byVoiceExit = true)
                return
            }
            enterAssistantBusy()
            onFollowUpCommand(best)
            return
        }

        // 3. Standby noise without wake word -> keep listening cleanly
        scheduleRestart(200L, recreate = false)
    }

    private fun scheduleRestart(delayMs: Long, recreate: Boolean) {
        if (!isMicListeningMode()) return
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.removeCallbacks(recreateAndRestartRunnable)
        mainHandler.postDelayed(
            if (recreate) recreateAndRestartRunnable else restartRunnable,
            delayMs
        )
    }

    private fun armWatchdog(timeoutMs: Long) {
        mainHandler.removeCallbacks(watchdogRunnable)
        mainHandler.postDelayed(watchdogRunnable, timeoutMs)
    }

    private fun emitState(nextMode: VoiceSessionMode, secondsRemaining: Int) {
        if (nextMode != lastReportedMode || secondsRemaining != lastReportedSeconds) {
            lastReportedMode = nextMode
            lastReportedSeconds = secondsRemaining
            onSessionStateChanged(nextMode, secondsRemaining)
        }
    }

    private fun destroyRecognizer() {
        runCatching {
            recognizer?.cancel()
            recognizer?.destroy()
        }
        recognizer = null
    }

    private fun preferredEnglishLocaleTag(): String {
        val def = Locale.getDefault()
        return if (def.language.equals("en", ignoreCase = true)) {
            def.toLanguageTag()
        } else {
            "en-US"
        }
    }

    companion object {
        const val CONVERSATION_TIMEOUT_MS = 15_000L
        private const val TICK_INTERVAL_MS = 250L
        private const val POST_TTS_SETTLE_MS = 380L
        private const val PARTIAL_WAKE_DEBOUNCE_MS = 750L

        // Exact 10 wake acknowledgements from suyogpawate-lab/jarvis `voice/wake_responses.py`
        val WAKE_PHRASES = listOf(
            "Yes, sir. I'm listening.",
            "At your service, sir.",
            "Go ahead. I'm ready.",
            "I'm here. What's the task?",
            "Ready when you are, sir.",
            "Online and listening.",
            "Of course, sir. Go ahead.",
            "Standing by for your instructions.",
            "Yes? How can I help?",
            "I'm listening. Proceed."
        )

        fun randomWakeAck(): String = WAKE_PHRASES.random()
    }
}
