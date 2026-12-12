package com.example.automation

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface AutomationOutcome {
    data object NotMatched : AutomationOutcome
    data class Handled(
        val reply: String,
        val logDetail: String,
        val category: String = "intent"
    ) : AutomationOutcome

    data class ScheduleRequest(
        val delayMs: Long,
        val commandToRun: String,
        val label: String,
        val reply: String
    ) : AutomationOutcome

    data object ContactsPermissionRequired : AutomationOutcome
}

/**
 * Standalone Android 10+ (API 29+) intent and automation engine mirroring
 * suyogpawate-lab/jarvis `android/android_tools.py`, `android/system_tools.py`,
 * and `automation/scheduler.py` without requiring Termux.
 */
class AndroidAutomationExecutor(private val context: Context) {
    private val contactResolver = AndroidContactResolver(context)

    fun tryHandle(rawInput: String, rememberedContactFacts: List<String> = emptyList()): AutomationOutcome {
        val text = rawInput.trim()
        val lower = text.lowercase(Locale.US)

        // 1. Scheduled reminders / delayed automations: "remind me in 5 minutes to ...", "in 30s ..."
        parseSchedule(text)?.let { return it }

        // 2. Flashlight / Torch
        if (lower.contains("flashlight") || lower.contains("torch")) {
            val turnOn = !lower.contains("off") && !lower.contains("disable")
            return toggleFlashlight(turnOn)
        }

        // 3. Volume controls
        if (lower == "mute" || lower == "mute volume" || lower == "silence volume") {
            return adjustVolume(mode = "mute")
        }
        if (lower.startsWith("volume up") || lower.contains("turn up the volume") || lower.contains("increase volume")) {
            return adjustVolume(mode = "up")
        }
        if (lower.startsWith("volume down") || lower.contains("turn down the volume") || lower.contains("decrease volume")) {
            return adjustVolume(mode = "down")
        }
        val volPctMatch = Regex("""(?:set\s+)?volume\s+(?:to\s+)?(\d{1,3})\s*%?""").find(lower)
        if (volPctMatch != null) {
            val pct = volPctMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 100) ?: 50
            return adjustVolume(mode = "percent", percent = pct)
        }

        // 4. Alarms & Timers
        parseTimer(lower)?.let { (seconds, label) ->
            return startTimer(seconds, label)
        }
        parseAlarm(lower)?.let { (hour, minute, label) ->
            return setAlarm(hour, minute, label)
        }

        // 5. Device Diagnostics (battery, storage, ram, system status, time/date)
        if (lower in setOf("battery", "battery status", "check battery") || lower.contains("battery level")) {
            return batteryReport()
        }
        if (lower in setOf("storage", "disk space", "check storage") || lower.contains("storage space")) {
            return storageReport()
        }
        if (lower in setOf("ram", "memory status", "device memory")) {
            return memoryReport()
        }
        if (lower in setOf("system diagnostics", "device status", "diagnostics", "status")) {
            return fullDiagnosticsReport()
        }
        if (lower in setOf("what time is it", "time", "current time", "what's the time", "whats the time")) {
            val formatted = SimpleDateFormat("h:mm a, EEEE MMM d", Locale.US).format(Date())
            return AutomationOutcome.Handled(
                reply = "It is currently $formatted.",
                logDetail = "Native clock read -> $formatted",
                category = "system"
            )
        }

        // 6. Settings Panels (Android 10+ Settings.Panel native sheets!)
        if (lower.contains("wifi settings") || lower.contains("wi-fi settings") || lower == "internet settings") {
            return launchIntent(
                Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY),
                "Opening the Android Internet & Wi-Fi panel.",
                "Settings.Panel.ACTION_INTERNET_CONNECTIVITY"
            )
        }
        if (lower.contains("bluetooth settings") || lower == "open bluetooth") {
            return launchIntent(
                Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
                "Opening Bluetooth settings.",
                "Settings.ACTION_BLUETOOTH_SETTINGS"
            )
        }
        if (lower.contains("volume panel") || lower.contains("sound settings")) {
            return launchIntent(
                Intent(Settings.Panel.ACTION_VOLUME),
                "Opening the Android volume control panel.",
                "Settings.Panel.ACTION_VOLUME"
            )
        }
        if (lower.contains("display settings") || lower.contains("brightness settings")) {
            return launchIntent(
                Intent(Settings.ACTION_DISPLAY_SETTINGS),
                "Opening display settings.",
                "Settings.ACTION_DISPLAY_SETTINGS"
            )
        }

        // 7. Camera
        if (lower in setOf("open camera", "launch camera", "take a photo", "take a picture")) {
            return launchIntent(
                Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
                "Opening the camera.",
                "MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA"
            )
        }

        // 8. Calls / Dialer. Resolve names from the Android address book;
        // never ask the owner to re-enter a saved contact's number.
        val callMatch = Regex("""^(?:(?:please|can you|could you)\s+)?(?:call|dial|phone)\s+(.+)$""", RegexOption.IGNORE_CASE).find(text)
        if (callMatch != null) {
            val recipient = callMatch.groupValues[1].trim().trimEnd('.', '!', '?')
            return when (val resolved = contactResolver.resolve(recipient, rememberedContactFacts)) {
                is ContactLookupResult.Found -> launchIntent(
                    Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(resolved.number)}")),
                    "Opening the dialer for ${resolved.displayName}. Review the number and tap Call to place the call.",
                    "ACTION_DIAL contact=${resolved.displayName}"
                )
                is ContactLookupResult.Ambiguous -> AutomationOutcome.Handled(
                    "I found more than one matching contact. Which one did you mean?\n" +
                        resolved.candidates.mapIndexed { index, item -> "${index + 1}. $item" }.joinToString("\n"),
                    "Contact lookup returned ${resolved.candidates.size} matches.",
                    "contacts"
                )
                ContactLookupResult.NotFound -> AutomationOutcome.Handled(
                    "I couldn't find '$recipient' in your Android contacts. Save this person in the Contacts app and ask again, or provide the number once.",
                    "No address-book match for recipient '$recipient'.",
                    "contacts"
                )
                ContactLookupResult.PermissionRequired -> AutomationOutcome.ContactsPermissionRequired
            }
        }

        // 9. SMS / Text
        val smsMatch = Regex("""^(?:text|sms|message)\s+([+\d\-()]{3,})\s+(?:saying\s+)?(.+)$""", RegexOption.IGNORE_CASE).find(text)
        if (smsMatch != null) {
            val number = smsMatch.groupValues[1].trim()
            val body = smsMatch.groupValues[2].trim()
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(number)}")).apply {
                putExtra("sms_body", body)
            }
            return launchIntent(intent, "Prepared SMS to $number.", "ACTION_SENDTO smsto:$number")
        }

        // 10. WhatsApp commands are routed to WhatsAppOutgoingDispatcher (supports contact names, Baileys Bridge, RemoteInput, and wa.me).

        // 11. Maps Navigation
        val navMatch = Regex("""^(?:navigate\s+to|directions\s+to|maps\s+to)\s+(.+)$""", RegexOption.IGNORE_CASE).find(text)
        if (navMatch != null) {
            val dest = navMatch.groupValues[1].trim()
            return launchIntent(
                Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(dest)}")),
                "Opening maps for $dest.",
                "ACTION_VIEW geo query=$dest"
            )
        }

        // 12. YouTube search
        val ytMatch = Regex("""^(?:search\s+youtube\s+for|youtube\s+search|play\s+on\s+youtube)\s+(.+)$""", RegexOption.IGNORE_CASE).find(text)
        if (ytMatch != null) {
            val query = ytMatch.groupValues[1].trim()
            val url = "https://www.youtube.com/results?search_query=${Uri.encode(query)}"
            return launchIntent(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)),
                "Searching YouTube for $query.",
                "ACTION_VIEW YouTube query=$query"
            )
        }

        // 13. Web search
        val searchMatch = Regex("""^(?:search\s+(?:google\s+)?for|google|web\s+search)\s+(.+)$""", RegexOption.IGNORE_CASE).find(text)
        if (searchMatch != null) {
            val query = searchMatch.groupValues[1].trim()
            val url = "https://www.google.com/search?q=${Uri.encode(query)}"
            return launchIntent(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)),
                "Searching the web for $query.",
                "ACTION_VIEW Google query=$query"
            )
        }

        // 14. Open URL directly
        val urlMatch = Regex("""^(?:open|go\s+to|visit)\s+(https?://\S+|(?:www\.)?[a-z0-9\-]+\.(?:com|org|net|io|dev|ai|in|co)(?:/\S*)?)$""", RegexOption.IGNORE_CASE).find(text)
        if (urlMatch != null) {
            val rawUrl = urlMatch.groupValues[1].trim()
            val normalized = if (rawUrl.startsWith("http", ignoreCase = true)) rawUrl else "https://$rawUrl"
            return launchIntent(
                Intent(Intent.ACTION_VIEW, Uri.parse(normalized)),
                "Opening $normalized.",
                "ACTION_VIEW $normalized"
            )
        }

        // 15. Open / Launch App using repo's APP_ALIASES + launcher discovery
        val appMatch = Regex("""^(?:open|launch|start)\s+(.+)$""", RegexOption.IGNORE_CASE).find(text)
        if (appMatch != null) {
            val target = appMatch.groupValues[1].trim().lowercase(Locale.US)
            if (target !in setOf("jarvis stack", "stack")) {
                launchAppByName(target)?.let { return it }
            }
        }

        return AutomationOutcome.NotMatched
    }

    private fun parseSchedule(text: String): AutomationOutcome.ScheduleRequest? {
        val remindRegex = Regex(
            """^(?:remind\s+me|schedule|automate)\s+in\s+(\d+)\s*(s|sec|secs|second|seconds|m|min|mins|minute|minutes|h|hr|hrs|hour|hours)\s+(?:to\s+)?(.+)$""",
            RegexOption.IGNORE_CASE
        )
        val shortRegex = Regex(
            """^in\s+(\d+)\s*(s|sec|secs|second|seconds|m|min|mins|minute|minutes|h|hr|hrs|hour|hours)\s+(.+)$""",
            RegexOption.IGNORE_CASE
        )
        val match = remindRegex.find(text) ?: shortRegex.find(text) ?: return null
        val amount = match.groupValues[1].toLongOrNull() ?: return null
        val unit = match.groupValues[2].lowercase(Locale.US)
        val task = match.groupValues[3].trim()
        if (task.isEmpty() || amount <= 0) return null

        val multiplierMs = when {
            unit.startsWith("h") -> 3_600_000L
            unit.startsWith("m") -> 60_000L
            else -> 1_000L
        }
        val delayMs = (amount * multiplierMs).coerceAtMost(86_400_000L)
        val friendlyUnit = when {
            unit.startsWith("h") -> if (amount == 1L) "hour" else "hours"
            unit.startsWith("m") -> if (amount == 1L) "minute" else "minutes"
            else -> if (amount == 1L) "second" else "seconds"
        }
        val isReminder = text.lowercase(Locale.US).startsWith("remind")
        return AutomationOutcome.ScheduleRequest(
            delayMs = delayMs,
            commandToRun = if (isReminder) "REMINDER: $task" else task,
            label = "$amount $friendlyUnit · $task",
            reply = "Scheduled in $amount $friendlyUnit: $task."
        )
    }

    private fun parseTimer(lower: String): Pair<Int, String>? {
        val regex = Regex("""(?:set\s+(?:a\s+)?timer\s+(?:for\s+)?|timer\s+(?:for\s+)?)(\d+)\s*(s|sec|secs|second|seconds|m|min|mins|minute|minutes|h|hr|hour|hours)(?:\s+(?:for|named)\s+(.+))?""")
        val m = regex.find(lower) ?: return null
        val value = m.groupValues[1].toIntOrNull() ?: return null
        val unit = m.groupValues[2]
        val label = m.groupValues[3].trim().ifEmpty { "JARVIS Timer" }
        val seconds = when {
            unit.startsWith("h") -> value * 3600
            unit.startsWith("m") -> value * 60
            else -> value
        }.coerceAtLeast(1)
        return seconds to label
    }

    private fun parseAlarm(lower: String): Triple<Int, Int, String>? {
        val regex = Regex("""(?:set\s+(?:an\s+)?alarm\s+(?:for\s+)?|alarm\s+(?:for\s+)?)(\d{1,2})(?::(\d{2}))?\s*(am|pm)?(?:\s+(?:for|named)\s+(.+))?""")
        val m = regex.find(lower) ?: return null
        var hour = m.groupValues[1].toIntOrNull() ?: return null
        val minute = m.groupValues[2].toIntOrNull() ?: 0
        val amPm = m.groupValues[3]
        val label = m.groupValues[4].trim().ifEmpty { "JARVIS Alarm" }
        if (amPm == "pm" && hour in 1..11) hour += 12
        if (amPm == "am" && hour == 12) hour = 0
        if (hour !in 0..23 || minute !in 0..59) return null
        return Triple(hour, minute, label)
    }

    private fun startTimer(seconds: Int, label: String): AutomationOutcome {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        }
        return launchIntent(intent, "Setting a timer for $seconds seconds ($label).", "ACTION_SET_TIMER ${seconds}s")
    }

    private fun setAlarm(hour: Int, minute: Int, label: String): AutomationOutcome {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        }
        val hhmm = String.format(Locale.US, "%02d:%02d", hour, minute)
        return launchIntent(intent, "Setting an alarm for $hhmm ($label).", "ACTION_SET_ALARM $hhmm")
    }

    private fun toggleFlashlight(enable: Boolean): AutomationOutcome {
        return runCatching {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val torchCameraId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return AutomationOutcome.Handled(
                reply = "No camera flash hardware detected on this device.",
                logDetail = "CameraManager: no flash unit",
                category = "hardware"
            )
            cm.setTorchMode(torchCameraId, enable)
            AutomationOutcome.Handled(
                reply = if (enable) "Flashlight turned on." else "Flashlight turned off.",
                logDetail = "CameraManager.setTorchMode($torchCameraId, $enable)",
                category = "hardware"
            )
        }.getOrElse { err ->
            AutomationOutcome.Handled(
                reply = "Could not toggle flashlight: ${err.message}",
                logDetail = "Torch error: ${err.message}",
                category = "hardware"
            )
        }
    }

    private fun adjustVolume(mode: String, percent: Int = 50): AutomationOutcome {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = AudioManager.STREAM_MUSIC
        val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
        return when (mode) {
            "up" -> {
                audio.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                AutomationOutcome.Handled("Media volume raised.", "AudioManager ADJUST_RAISE", "hardware")
            }

            "down" -> {
                audio.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                AutomationOutcome.Handled("Media volume lowered.", "AudioManager ADJUST_LOWER", "hardware")
            }

            "mute" -> {
                audio.setStreamVolume(stream, 0, AudioManager.FLAG_SHOW_UI)
                AutomationOutcome.Handled("Media volume muted.", "AudioManager volume=0", "hardware")
            }

            else -> {
                val target = ((percent / 100f) * max).toInt().coerceIn(0, max)
                audio.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
                AutomationOutcome.Handled("Media volume set to $percent percent.", "AudioManager volume=$target/$max", "hardware")
            }
        }
    }

    private fun batteryReport(): AutomationOutcome {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        val status = if (charging) "charging" else "on battery"
        return AutomationOutcome.Handled(
            reply = "Battery is at $level percent and currently $status.",
            logDetail = "BatteryManager: level=$level% charging=$charging",
            category = "system"
        )
    }

    private fun storageReport(): AutomationOutcome {
        val stat = StatFs(Environment.getDataDirectory().path)
        val availGb = stat.availableBytes / (1024.0 * 1024.0 * 1024.0)
        val totalGb = stat.totalBytes / (1024.0 * 1024.0 * 1024.0)
        val reply = String.format(Locale.US, "Internal storage has %.1f GB free out of %.1f GB total.", availGb, totalGb)
        return AutomationOutcome.Handled(reply, "StatFs: $reply", "system")
    }

    private fun memoryReport(): AutomationOutcome {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val availGb = info.availMem / (1024.0 * 1024.0 * 1024.0)
        val totalGb = info.totalMem / (1024.0 * 1024.0 * 1024.0)
        val reply = String.format(Locale.US, "Device RAM has %.2f GB available out of %.2f GB total.", availGb, totalGb)
        return AutomationOutcome.Handled(reply, "ActivityManager: $reply", "system")
    }

    private fun fullDiagnosticsReport(): AutomationOutcome {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val availRam = memInfo.availMem / (1024.0 * 1024.0 * 1024.0)
        val totalRam = memInfo.totalMem / (1024.0 * 1024.0 * 1024.0)
        val stat = StatFs(Environment.getDataDirectory().path)
        val freeStorage = stat.availableBytes / (1024.0 * 1024.0 * 1024.0)
        val reply = String.format(
            Locale.US,
            "Diagnostics nominal. %s running Android %s (API %d). Battery %d%%, RAM %.2f of %.2f GB free, storage %.1f GB available.",
            Build.MODEL,
            Build.VERSION.RELEASE,
            Build.VERSION.SDK_INT,
            level,
            availRam,
            totalRam,
            freeStorage
        )
        return AutomationOutcome.Handled(reply, "Native diagnostics complete", "system")
    }

    private fun launchAppByName(alias: String): AutomationOutcome? {
        val pm = context.packageManager
        val pkg = APP_ALIASES[alias] ?: APP_ALIASES.entries.firstOrNull { (k, _) ->
            alias == k || alias.contains(k)
        }?.value

        if (pkg != null) {
            val intent = pm.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                return launchIntent(intent, "Opening $alias.", "Launch package $pkg")
            }
            return AutomationOutcome.Handled(
                reply = "$alias ($pkg) does not appear to be installed on this device.",
                logDetail = "Package not installed: $pkg",
                category = "intent"
            )
        }

        // Dynamic match against launcher apps declared in manifest <queries>
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val resolved = pm.queryIntentActivities(mainIntent, 0)
        val match = resolved.firstOrNull { info ->
            val label = info.loadLabel(pm).toString().lowercase(Locale.US)
            label == alias || label.contains(alias)
        }
        if (match != null) {
            val foundPkg = match.activityInfo.packageName
            val launch = pm.getLaunchIntentForPackage(foundPkg)
            if (launch != null) {
                val appLabel = match.loadLabel(pm).toString()
                return launchIntent(launch, "Opening $appLabel.", "Launch resolved app $foundPkg")
            }
        }
        return null
    }

    private fun launchIntent(intent: Intent, successReply: String, logDetail: String): AutomationOutcome {
        return runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            AutomationOutcome.Handled(successReply, logDetail, "intent")
        }.getOrElse { err ->
            AutomationOutcome.Handled(
                reply = "Unable to complete that action on this device (${err.message}).",
                logDetail = "Intent failed ($logDetail): ${err.message}",
                category = "intent"
            )
        }
    }

    companion object {
        // Mirrors suyogpawate-lab/jarvis `android/android_tools.py` APP_ALIASES
        val APP_ALIASES: Map<String, String> = mapOf(
            "whatsapp" to "com.whatsapp",
            "discord" to "com.discord",
            "truecaller" to "com.truecaller",
            "instagram" to "com.instagram.android",
            "threads" to "com.instagram.barcelona",
            "twitter" to "com.twitter.android",
            "x" to "com.twitter.android",
            "facebook" to "com.facebook.katana",
            "messenger" to "com.facebook.orca",
            "telegram" to "org.telegram.messenger",
            "snapchat" to "com.snapchat.android",
            "reddit" to "com.reddit.frontpage",
            "chatgpt" to "com.openai.chatgpt",
            "claude" to "com.anthropic.claude",
            "grok" to "ai.x.grok",
            "gemini" to "com.google.android.apps.bard",
            "copilot" to "com.microsoft.copilot",
            "chrome" to "com.android.chrome",
            "google chrome" to "com.android.chrome",
            "firefox" to "org.mozilla.firefox",
            "brave" to "com.brave.browser",
            "edge" to "com.microsoft.emmx",
            "youtube" to "com.google.android.youtube",
            "youtube music" to "com.google.android.apps.youtube.music",
            "spotify" to "com.spotify.music",
            "gmail" to "com.google.android.gm",
            "maps" to "com.google.android.apps.maps",
            "google maps" to "com.google.android.apps.maps",
            "drive" to "com.google.android.apps.docs",
            "google drive" to "com.google.android.apps.docs",
            "photos" to "com.google.android.apps.photos",
            "google photos" to "com.google.android.apps.photos",
            "files" to "com.google.android.apps.nbu.files",
            "play store" to "com.android.vending",
            "calendar" to "com.google.android.calendar",
            "calculator" to "com.google.android.calculator",
            "contacts" to "com.google.android.contacts",
            "phone" to "com.google.android.dialer",
            "messages" to "com.google.android.apps.messaging",
            "settings" to "com.android.settings",
            "clock" to "com.google.android.deskclock",
        )
    }
}
