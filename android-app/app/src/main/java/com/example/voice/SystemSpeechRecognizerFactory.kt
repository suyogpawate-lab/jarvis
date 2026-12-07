package com.example.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * Resolves a real system [RecognitionService] outside our own package when creating a
 * [SpeechRecognizer]. This prevents self-binding loops when JARVIS is selected as the
 * device's default digital assistant on Android 10-16.
 */
object SystemSpeechRecognizerFactory {

    private val PREFERRED_PACKAGES = listOf(
        "com.google.android.tts",
        "com.google.android.as",
        "com.google.android.googlequicksearchbox",
        "com.samsung.android.bixby.agent"
    )

    fun isAvailable(context: Context): Boolean {
        return findExternalRecognizerComponent(context) != null ||
            SpeechRecognizer.isRecognitionAvailable(context)
    }

    fun create(context: Context): SpeechRecognizer {
        val external = findExternalRecognizerComponent(context)
        return if (external != null) {
            runCatching { SpeechRecognizer.createSpeechRecognizer(context, external) }
                .getOrElse { SpeechRecognizer.createSpeechRecognizer(context) }
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }
    }

    fun findExternalRecognizerComponent(context: Context): ComponentName? {
        val pm = context.packageManager
        val intent = Intent(RecognitionService.SERVICE_INTERFACE)
        val services = runCatching { pm.queryIntentServices(intent, 0) }
            .getOrDefault(emptyList())
            .mapNotNull { it.serviceInfo }
            .filter { !it.packageName.equals(context.packageName, ignoreCase = true) }

        if (services.isEmpty()) return null

        for (pkg in PREFERRED_PACKAGES) {
            val match = services.firstOrNull { it.packageName.equals(pkg, ignoreCase = true) }
            if (match != null) {
                return ComponentName(match.packageName, match.name)
            }
        }
        val first = services.first()
        return ComponentName(first.packageName, first.name)
    }
}
