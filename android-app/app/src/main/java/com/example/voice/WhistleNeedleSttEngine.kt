package com.example.voice

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Fully local Whistle speech transcription through the repository's Android ARM64 Needle runner.
 * Model and executable are extracted into app-private storage; no Termux, Python, network, or
 * external storage permission is required.
 */
class WhistleNeedleSttEngine(context: Context) {

    private val appContext = context.applicationContext

    suspend fun transcribe(wavBytes: ByteArray): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(wavBytes.size > 44) { "Recorded WAV is empty or too short." }
            val runtimeDir = File(appContext.filesDir, "engines/whistle-needle").apply { mkdirs() }
            val runner = copyAsset("whistle/needle", File(runtimeDir, "needle"))
            val model = copyAsset("whistle/whistle.cact", File(runtimeDir, "whistle.cact"))
            check(runner.setExecutable(true, true) || runner.canExecute()) {
                "Could not mark the bundled Needle runner executable."
            }
            val wav = File(runtimeDir, "input_${UUID.randomUUID()}.wav")
            wav.writeBytes(wavBytes)

            try {
                val process = ProcessBuilder(
                    runner.absolutePath,
                    "--model", model.absolutePath,
                    "--audio", wav.absolutePath,
                    "--audio-language", "en"
                ).directory(runtimeDir).apply {
                    environment()["LD_LIBRARY_PATH"] =
                        runtimeDir.absolutePath + ":" + (environment()["LD_LIBRARY_PATH"] ?: "")
                }.start()

                val stdout = AtomicReference("")
                val stderr = AtomicReference("")
                val outThread = Thread {
                    stdout.set(process.inputStream.bufferedReader().use { it.readText() })
                }.apply { isDaemon = true; start() }
                val errThread = Thread {
                    stderr.set(process.errorStream.bufferedReader().use { it.readText() })
                }.apply { isDaemon = true; start() }

                if (!process.waitFor(30, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    throw IllegalStateException("Whistle/Needle transcription timed out after 30 seconds.")
                }
                outThread.join(1_000)
                errThread.join(1_000)

                val output = stdout.get().trim()
                if (process.exitValue() != 0) {
                    throw IllegalStateException(
                        "Needle exited with code ${process.exitValue()}: ${stderr.get().takeLast(500).ifBlank { output.takeLast(500) }}"
                    )
                }

                val payload = output.lineSequence().toList().asReversed()
                    .firstNotNullOfOrNull { line ->
                        runCatching { JSONObject(line.trim()) }
                            .getOrNull()
                            ?.takeIf { it.has("text") }
                    } ?: throw IllegalStateException(
                        "Needle returned no transcription JSON: ${output.takeLast(500)}"
                    )

                payload.optString("text").trim()
            } finally {
                wav.delete()
            }
        }
    }

    private fun copyAsset(assetPath: String, destination: File): File {
        if (!destination.isFile || destination.length() == 0L) {
            destination.parentFile?.mkdirs()
            appContext.assets.open(assetPath).use { input ->
                destination.outputStream().use { output -> input.copyTo(output) }
            }
        }
        check(destination.isFile && destination.length() > 0L) {
            "Bundled voice asset is missing: $assetPath"
        }
        return destination
    }
}
