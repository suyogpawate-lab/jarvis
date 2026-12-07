package com.example.termux

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import com.example.model.TtsProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/**
 * Direct Android -> Termux bridge using Termux's official RUN_COMMAND service intent.
 * Supports background execution with PendingIntent stdout/stderr capture as well as
 * foreground interactive Termux sessions for suyogpawate-lab/jarvis.
 */
class TermuxBridge(private val context: Context) {

    private val requestCounter = AtomicInteger(1000)

    fun isTermuxInstalled(): Boolean = isPackageInstalled(TERMUX_PACKAGE)

    fun isTermuxApiInstalled(): Boolean = isPackageInstalled(TERMUX_API_PACKAGE)

    private fun isPackageInstalled(packageName: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, 0)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun openTermuxApp(): Result<Unit> {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(TERMUX_PACKAGE)
            ?: return Result.failure(IllegalStateException("Termux ($TERMUX_PACKAGE) is not installed on this device."))
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(launchIntent) }
    }

    /**
     * Dispatches a shell script to Termux's /data/data/com.termux/files/usr/bin/bash
     * and optionally awaits its stdout/stderr via TermuxResultReceiver.
     */
    suspend fun runBash(
        script: String,
        workdir: String,
        label: String,
        background: Boolean = true,
        awaitResult: Boolean = true,
        timeoutMs: Long = 20_000L
    ): Result<TermuxCommandResult?> {
        if (!isTermuxInstalled()) {
            return Result.failure(
                IllegalStateException(
                    "Termux is not installed. Install Termux from F-Droid and enable allow-external-apps=true in ~/.termux/termux.properties."
                )
            )
        }

        val requestId = requestCounter.incrementAndGet()
        val intent = Intent(ACTION_RUN_COMMAND).apply {
            setClassName(TERMUX_PACKAGE, TERMUX_RUN_COMMAND_SERVICE)
            putExtra(EXTRA_COMMAND_PATH, TERMUX_BASH)
            putExtra(EXTRA_ARGUMENTS, arrayOf("-lc", script))
            putExtra(EXTRA_WORKDIR, workdir)
            putExtra(EXTRA_BACKGROUND, background)
            putExtra(EXTRA_SESSION_ACTION, if (background) "0" else "2")
            putExtra(EXTRA_COMMAND_LABEL, label)
            putExtra(EXTRA_COMMAND_DESCRIPTION, "JARVIS Android companion: $label")
        }

        if (awaitResult) {
            val callbackIntent = Intent(context, TermuxResultReceiver::class.java).apply {
                putExtra(TermuxResultReceiver.EXTRA_REQUEST_ID, requestId)
                putExtra(TermuxResultReceiver.EXTRA_REQUEST_LABEL, label)
            }
            val flags = PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pendingIntent = PendingIntent.getBroadcast(context, requestId, callbackIntent, flags)
            intent.putExtra(EXTRA_PENDING_INTENT, pendingIntent)
        }

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            if (!awaitResult) {
                Result.success(null)
            } else {
                val received = withTimeoutOrNull(timeoutMs) {
                    TermuxResultBus.results.first { it.requestId == requestId }
                }
                if (received == null) {
                    Result.failure(
                        IllegalStateException(
                            "Termux did not return a result within ${timeoutMs / 1000}s. Verify allow-external-apps=true in ~/.termux/termux.properties and grant RUN_COMMAND permission."
                        )
                    )
                } else {
                    Result.success(received)
                }
            }
        } catch (sec: SecurityException) {
            Result.failure(
                IllegalStateException(
                    "Termux RUN_COMMAND permission denied. Grant Termux external apps permission in Android App Settings and set allow-external-apps=true in ~/.termux/termux.properties.",
                    sec
                )
            )
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Starts jarvis_http_bridge.py (21339) and jarvis_ui.py / jarvis_web.py (8765) inside Termux.
     */
    suspend fun startJarvisStack(jarvisDir: String, webPort: Int, bridgePort: Int): Result<TermuxCommandResult?> {
        val dir = shellQuote(jarvisDir)
        val script = buildString {
            append("cd ").append(dir).append(" || exit 1\n")
            append("mkdir -p data voice/runtime\n")
            append("if ! pgrep -f 'jarvis_http_bridge.py' >/dev/null 2>&1; then\n")
            append("  nohup python jarvis_http_bridge.py >> data/http_bridge.log 2>&1 &\n")
            append("  echo '[TERMUX] Started jarvis_http_bridge.py on :$bridgePort'\n")
            append("else\n")
            append("  echo '[TERMUX] jarvis_http_bridge.py already running'\n")
            append("fi\n")
            append("if ! pgrep -f 'jarvis_ui.py|jarvis_web.py|jarvis.py' >/dev/null 2>&1; then\n")
            append("  JARVIS_WEB=1 JARVIS_WEB_PORT=$webPort nohup python -c ")
            append("'import jarvis, jarvis_ui, jarvis_web, time; jarvis.init_services(); url=jarvis_web.start(jarvis_ui, jarvis); print(\"[TERMUX] JARVIS Web ready at\", url, flush=True); ")
            append("exec(\"while True: time.sleep(60)\")' >> data/ui.log 2>&1 &\n")
            append("  echo '[TERMUX] Started headless JARVIS Web + Services on :$webPort'\n")
            append("else\n")
            append("  echo '[TERMUX] JARVIS runtime already active'\n")
            append("fi\n")
            append("sleep 1\n")
            append("ps -ef | grep -E 'jarvis|omniroute|knowledge_hub' | grep -v grep || true")
        }
        return runBash(
            script = script,
            workdir = jarvisDir,
            label = "Start JARVIS Stack",
            background = true,
            awaitResult = true,
            timeoutMs = 15_000L
        )
    }

    /**
     * Opens an interactive foreground Termux terminal running `python jarvis_ui.py`.
     */
    suspend fun launchInteractiveJarvisUi(jarvisDir: String): Result<TermuxCommandResult?> {
        val script = "cd ${shellQuote(jarvisDir)} && python jarvis_ui.py"
        return runBash(
            script = script,
            workdir = jarvisDir,
            label = "Interactive JARVIS UI",
            background = false,
            awaitResult = false
        )
    }

    /**
     * Runs a command through suyogpawate-lab/jarvis's exact CLI bridge (`jarvis_bridge.py`).
     */
    suspend fun dispatchViaJarvisBridge(jarvisDir: String, command: String): Result<TermuxCommandResult?> {
        val script = "cd ${shellQuote(jarvisDir)} && python jarvis_bridge.py ${shellQuote(command)}"
        return runBash(
            script = script,
            workdir = jarvisDir,
            label = "jarvis_bridge.py",
            background = true,
            awaitResult = true,
            timeoutMs = 35_000L
        )
    }

    /**
     * Runs a coding task inside Termux using the repo's `JARVIS_CODING_COMMAND` template
     * (default: `claude -p {prompt}`, or `codex {prompt}`), safely shell-quoting `{prompt}` and `{workspace}`.
     */
    suspend fun runCodingAgent(
        jarvisDir: String,
        commandTemplate: String,
        prompt: String
    ): Result<TermuxCommandResult?> {
        val safeTemplate = commandTemplate.trim().ifEmpty { "claude -p {prompt}" }
        val expanded = safeTemplate
            .replace("{prompt}", shellQuote(prompt))
            .replace("{workspace}", shellQuote(jarvisDir))
        val script = "cd ${shellQuote(jarvisDir)} || exit 1\n$expanded"
        return runBash(
            script = script,
            workdir = jarvisDir,
            label = "Coding Agent",
            background = true,
            awaitResult = true,
            timeoutMs = 60_000L
        )
    }

    /**
     * Transcribes a recorded 16kHz mono 16-bit PCM WAV using the repo's EXACT Whistle + Needle ARM64 binary:
     *   ~/jarvis/android-arm64/needle --model ~/jarvis/whistle.cact --audio <wav> --audio-language en
     */
    suspend fun transcribeWithWhistleNeedle(
        jarvisDir: String,
        wavBytes: ByteArray
    ): Result<TermuxCommandResult?> {
        val b64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val script = buildString {
            append("cd ").append(shellQuote(jarvisDir)).append(" || exit 1\n")
            append("mkdir -p voice/runtime\n")
            append("python -c \"import base64, pathlib; pathlib.Path('voice/runtime/_app_stream.wav').write_bytes(base64.b64decode('")
            append(b64)
            append("'))\"\n")
            append("export LD_LIBRARY_PATH=\"${'$'}PWD/android-arm64:${'$'}{LD_LIBRARY_PATH:-}\"\n")
            append("if [ ! -x android-arm64/needle ] || [ ! -f whistle.cact ]; then\n")
            append("  echo 'ERROR: Missing android-arm64/needle or whistle.cact. Run: bash install.sh --with-voice' >&2\n")
            append("  exit 2\n")
            append("fi\n")
            append("./android-arm64/needle --model whistle.cact --audio voice/runtime/_app_stream.wav --audio-language en")
        }
        return runBash(
            script = script,
            workdir = jarvisDir,
            label = "Whistle/Needle STT",
            background = true,
            awaitResult = true,
            timeoutMs = 30_000L
        )
    }

    /**
     * Transcribes a recorded 16kHz mono 16-bit PCM WAV using the repo's EXACT Vosk STT class (`voice/stt.py`).
     */
    suspend fun transcribeWithVosk(
        jarvisDir: String,
        wavBytes: ByteArray
    ): Result<TermuxCommandResult?> {
        val b64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val script = buildString {
            append("cd ").append(shellQuote(jarvisDir)).append(" || exit 1\n")
            append("python - <<'PY'\n")
            append("import base64, io, wave\n")
            append("from voice.stt import VoskSTT\n")
            append("raw = base64.b64decode('").append(b64).append("')\n")
            append("with wave.open(io.BytesIO(raw), 'rb') as wf:\n")
            append("    pcm = wf.readframes(wf.getnframes())\n")
            append("stt = VoskSTT()\n")
            append("stt.load()\n")
            append("part = stt.accept_audio(pcm)\n")
            append("final = stt.final()\n")
            append("print((part + ' ' + final).strip())\n")
            append("PY")
        }
        return runBash(
            script = script,
            workdir = jarvisDir,
            label = "Vosk Offline STT",
            background = true,
            awaitResult = true,
            timeoutMs = 25_000L
        )
    }

    /**
     * Starts or stops the repo's exact background wake-word + Whistle listener (`voice/listener.py`).
     */
    suspend fun toggleTermuxVoiceListener(jarvisDir: String, enable: Boolean): Result<TermuxCommandResult?> {
        val script = if (enable) {
            buildString {
                append("cd ").append(shellQuote(jarvisDir)).append(" || exit 1\n")
                append("if pgrep -f 'voice.listener' >/dev/null 2>&1; then\n")
                append("  echo '[VOICE] Listener daemon already running'\n")
                append("else\n")
                append("  nohup python -c \"import queue, time; from voice.listener import VoiceListener; q=queue.Queue(); l=VoiceListener(q).start(); exec('while True: time.sleep(5)')\" >> voice/runtime/listener.log 2>&1 &\n")
                append("  echo '[VOICE] Started OpenWakeWord + Whistle listener daemon'\n")
                append("fi")
            }
        } else {
            "pkill -f 'voice.listener' && echo '[VOICE] Stopped listener daemon' || echo '[VOICE] Listener was not running'"
        }
        return runBash(
            script = script,
            workdir = jarvisDir,
            label = if (enable) "Start Voice Listener" else "Stop Voice Listener",
            background = true,
            awaitResult = true,
            timeoutMs = 12_000L
        )
    }

    /**
     * Speaks text through the repo's EXACT `voice.tts_manager` using the chosen JARVIS_TTS_PROVIDER
     * (edge: en-GB-RyanNeural -20Hz -6%, kitten: KittenTTS Pico ONNX, phonon, sherpa, piper, kokoro, say).
     */
    suspend fun speakViaJarvisTts(
        jarvisDir: String,
        provider: TtsProvider,
        text: String
    ): Result<TermuxCommandResult?> {
        val b64Text = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val script = buildString {
            append("cd ").append(shellQuote(jarvisDir)).append(" || exit 1\n")
            append("JARVIS_TTS_PROVIDER=").append(provider.envKey).append(" python - <<'PY'\n")
            append("import base64\n")
            append("from voice.tts_manager import TTSManager\n")
            append("text = base64.b64decode('").append(b64Text).append("').decode('utf-8')\n")
            append("mgr = TTSManager()\n")
            append("ok = mgr._speak_with_fallbacks(text, gen=0)\n")
            append("print(f'[TTS] provider={mgr.last_provider or \"").append(provider.envKey).append("\"} ok={ok}')\n")
            append("PY")
        }
        return runBash(
            script = script,
            workdir = jarvisDir,
            label = "TTS (${provider.envKey})",
            background = true,
            awaitResult = true,
            timeoutMs = 45_000L
        )
    }

    /**
     * Interrupts any running mpv/paplay/TTS playback inside Termux (`voice.tts.interrupt()`).
     */
    suspend fun interruptJarvisTts(jarvisDir: String): Result<TermuxCommandResult?> {
        val script = buildString {
            append("cd ").append(shellQuote(jarvisDir)).append(" 2>/dev/null || true\n")
            append("python -c \"from voice.tts import interrupt; interrupt()\" 2>/dev/null || true\n")
            append("pkill -f 'mpv.*jarvis|paplay' 2>/dev/null || true\n")
            append("echo '[TTS] Speech interrupted'")
        }
        return runBash(
            script = script,
            workdir = jarvisDir,
            label = "Interrupt TTS",
            background = true,
            awaitResult = true,
            timeoutMs = 8_000L
        )
    }

    /**
     * Syncs JARVIS_TTS_PROVIDER in ~/jarvis/.env so the repo's Termux runtime matches the app selector.
     */
    suspend fun syncTtsProviderEnv(jarvisDir: String, provider: TtsProvider): Result<TermuxCommandResult?> {
        val script = buildString {
            append("cd ").append(shellQuote(jarvisDir)).append(" || exit 1\n")
            append("python - <<'PY'\n")
            append("from pathlib import Path\n")
            append("p = Path('.env')\n")
            append("lines = p.read_text(encoding='utf-8').splitlines() if p.exists() else []\n")
            append("out, found = [], False\n")
            append("for line in lines:\n")
            append("    if line.strip().startswith('JARVIS_TTS_PROVIDER='):\n")
            append("        out.append('JARVIS_TTS_PROVIDER=").append(provider.envKey).append("')\n")
            append("        found = True\n")
            append("    else:\n")
            append("        out.append(line)\n")
            append("if not found:\n")
            append("    out.append('JARVIS_TTS_PROVIDER=").append(provider.envKey).append("')\n")
            append("p.write_text('\\n'.join(out) + '\\n', encoding='utf-8')\n")
            append("print('[ENV] JARVIS_TTS_PROVIDER=").append(provider.envKey).append("')\n")
            append("PY")
        }
        return runBash(
            script = script,
            workdir = jarvisDir,
            label = "Sync .env TTS",
            background = true,
            awaitResult = true,
            timeoutMs = 10_000L
        )
    }

    /**
     * Tails the real log files generated by suyogpawate-lab/jarvis inside Termux:
     *   data/ui.log, data/services.log, data/http_bridge.log, voice/runtime/listener.log
     */
    suspend fun pullTermuxLogTail(jarvisDir: String, lines: Int = 25): Result<TermuxCommandResult?> {
        val script = buildString {
            append("cd ").append(shellQuote(jarvisDir)).append(" || exit 1\n")
            append("for f in data/ui.log data/services.log data/http_bridge.log voice/runtime/listener.log; do\n")
            append("  if [ -f \"${'$'}f\" ]; then\n")
            append("    echo \"--- ${'$'}f ---\"\n")
            append("    tail -n $lines \"${'$'}f\"\n")
            append("  fi\n")
            append("done")
        }
        return runBash(
            script = script,
            workdir = jarvisDir,
            label = "Tail JARVIS logs",
            background = true,
            awaitResult = true,
            timeoutMs = 10_000L
        )
    }

    companion object {
        const val TERMUX_PACKAGE = "com.termux"
        const val TERMUX_API_PACKAGE = "com.termux.api"
        const val TERMUX_RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
        const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
        const val TERMUX_BASH = "/data/data/com.termux/files/usr/bin/bash"

        const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
        const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
        const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
        const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
        const val EXTRA_SESSION_ACTION = "com.termux.RUN_COMMAND_SESSION_ACTION"
        const val EXTRA_COMMAND_LABEL = "com.termux.RUN_COMMAND_COMMAND_LABEL"
        const val EXTRA_COMMAND_DESCRIPTION = "com.termux.RUN_COMMAND_COMMAND_DESCRIPTION"
        const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_RESULT_PENDING_INTENT"

        fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"
    }
}
