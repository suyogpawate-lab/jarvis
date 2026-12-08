package com.example.assistant

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.util.Log
import com.example.voice.SystemSpeechRecognizerFactory

private const val ASSISTANT_TAG = "JarvisGlobalAssistant"

/**
 * Official Android [VoiceInteractionService] allowing JARVIS to be selected as the device's
 * Default Digital Assistant App (Settings -> Default apps -> Digital assistant app) so long-pressing
 * the power/home button or swiping from the screen corner summons JARVIS globally.
 */
class JarvisVoiceInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        Log.i(ASSISTANT_TAG, "JARVIS VoiceInteractionService ready as global device assistant")
    }
}

/**
 * Creates [JarvisVoiceInteractionSession] instances whenever the user triggers the system
 * assist gesture from any app or the lock screen.
 */
class JarvisVoiceInteractionSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        return JarvisVoiceInteractionSession(this)
    }
}

/**
 * Handles the system assist invocation, extracts sanitized on-screen context via [onHandleAssist],
 * and immediately displays our translucent [JarvisAssistantActivity] floating bottom sheet.
 */
class JarvisVoiceInteractionSession(context: Context) : VoiceInteractionSession(context) {

    private var launchedOverlay = false

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        launchedOverlay = false
        launchGlobalAssistantSheet()
    }

    override fun onHandleAssist(state: AssistState) {
        super.onHandleAssist(state)
        val extracted = runCatching {
            GlobalAssistantHelper.extractScreenContext(
                context = context,
                structure = state.assistStructure,
                content = state.assistContent
            )
        }.getOrNull()
        if (extracted != null) {
            GlobalAssistantBus.publishScreenContext(extracted)
        }
        if (!launchedOverlay) {
            launchGlobalAssistantSheet()
        }
    }

    private fun launchGlobalAssistantSheet() {
        launchedOverlay = true
        val intent = Intent(context, JarvisAssistantActivity::class.java).apply {
            action = Intent.ACTION_ASSIST
            putExtra(JarvisAssistantActivity.EXTRA_AUTO_VOICE, true)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        }
        runCatching {
            startAssistantActivity(intent)
        }.onFailure {
            runCatching { context.startActivity(intent) }
        }
        // Hand control cleanly to the translucent activity so IME keyboard & Compose behave identically on all OEMs
        finish()
    }
}

/**
 * Lightweight proxy [RecognitionService] required by Android 10-11 `VoiceInteractionServiceInfo`
 * so JARVIS is recognized as a full system digital assistant on every Android version while
 * transparently delegating speech recognition to the device's real system speech engine.
 */
class JarvisRecognitionService : RecognitionService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var delegateRecognizer: SpeechRecognizer? = null

    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        val cb = listener ?: return
        mainHandler.post {
            cleanupDelegate()
            val externalComponent = SystemSpeechRecognizerFactory.findExternalRecognizerComponent(this)
            if (externalComponent == null) {
                runCatching { cb.error(SpeechRecognizer.ERROR_CLIENT) }
                return@post
            }
            val sr = runCatching {
                SpeechRecognizer.createSpeechRecognizer(this, externalComponent)
            }.getOrNull()
            if (sr == null) {
                runCatching { cb.error(SpeechRecognizer.ERROR_CLIENT) }
                return@post
            }
            delegateRecognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    runCatching { cb.readyForSpeech(params ?: Bundle()) }
                }

                override fun onBeginningOfSpeech() {
                    runCatching { cb.beginningOfSpeech() }
                }

                override fun onRmsChanged(rmsdB: Float) {
                    runCatching { cb.rmsChanged(rmsdB) }
                }

                override fun onBufferReceived(buffer: ByteArray?) {
                    if (buffer != null) runCatching { cb.bufferReceived(buffer) }
                }

                override fun onEndOfSpeech() {
                    runCatching { cb.endOfSpeech() }
                }

                override fun onError(error: Int) {
                    runCatching { cb.error(error) }
                }

                override fun onResults(results: Bundle?) {
                    runCatching { cb.results(results ?: Bundle()) }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    runCatching { cb.partialResults(partialResults ?: Bundle()) }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })

            val forwardIntent = Intent(recognizerIntent ?: Intent())
            runCatching { sr.startListening(forwardIntent) }.onFailure {
                runCatching { cb.error(SpeechRecognizer.ERROR_CLIENT) }
            }
        }
    }

    override fun onCancel(listener: Callback?) {
        mainHandler.post { cleanupDelegate() }
    }

    override fun onStopListening(listener: Callback?) {
        mainHandler.post {
            runCatching { delegateRecognizer?.stopListening() }
        }
    }

    override fun onDestroy() {
        mainHandler.post { cleanupDelegate() }
        super.onDestroy()
    }

    private fun cleanupDelegate() {
        runCatching {
            delegateRecognizer?.cancel()
            delegateRecognizer?.destroy()
        }
        delegateRecognizer = null
    }
}
