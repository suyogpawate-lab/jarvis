package com.example.automation

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.MainActivity
import com.example.model.ScheduledTaskItem
import org.json.JSONArray
import org.json.JSONObject

object NativeScheduledAutomationStore {
    private const val PREFS = "jarvis_native_scheduled_tasks"
    private const val KEY_ROWS = "rows"

    @Synchronized
    fun list(context: Context): List<ScheduledTaskItem> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ROWS, "[]")
        val array = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return (0 until array.length()).mapNotNull { index ->
            val row = array.optJSONObject(index) ?: return@mapNotNull null
            val id = row.optString("id")
            if (id.isBlank()) return@mapNotNull null
            ScheduledTaskItem(
                id = id,
                command = row.optString("command"),
                triggerAtMs = row.optLong("triggerAtMs"),
                label = row.optString("label")
            )
        }.filter { it.triggerAtMs > System.currentTimeMillis() }
    }

    @Synchronized
    fun put(context: Context, item: ScheduledTaskItem) {
        val rows = list(context).toMutableList().apply { removeAll { it.id == item.id }; add(item) }
        save(context, rows)
    }

    @Synchronized
    fun remove(context: Context, id: String) {
        save(context, list(context).filterNot { it.id == id })
    }

    private fun save(context: Context, rows: List<ScheduledTaskItem>) {
        val array = JSONArray()
        rows.forEach { item ->
            array.put(JSONObject()
                .put("id", item.id)
                .put("command", item.command)
                .put("triggerAtMs", item.triggerAtMs)
                .put("label", item.label))
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_ROWS, array.toString()).apply()
    }
}

/**
 * Durable Android-native scheduler. WorkManager keeps a queued task across app
 * process death and reboot; actual execution remains best-effort under Doze.
 */
class NativeScheduledAutomationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY_ID).orEmpty()
        val command = inputData.getString(KEY_COMMAND).orEmpty()
        val label = inputData.getString(KEY_LABEL).orEmpty()
        if (id.isBlank() || command.isBlank()) return Result.failure()

        try {
            if (command.startsWith("REMINDER: ")) {
                val message = command.removePrefix("REMINDER: ").trim()
                notify("JARVIS reminder", message)
                return Result.success()
            }

            when (val outcome = AndroidAutomationExecutor(applicationContext).tryHandle(command)) {
                is AutomationOutcome.Handled -> notify(
                    label.ifBlank { "JARVIS scheduled action" },
                    outcome.reply
                )
                AutomationOutcome.ContactsPermissionRequired -> notify(
                    "JARVIS needs permission",
                    "Open JARVIS and allow Contacts access before this scheduled call can be prepared."
                )
                is AutomationOutcome.ScheduleRequest -> notify(
                    "JARVIS scheduled action",
                    "A nested scheduled task cannot be started from a background task."
                )
                AutomationOutcome.NotMatched -> notify(
                    "JARVIS scheduled task is due",
                    "Open JARVIS to run: $command"
                )
            }
            return Result.success()
        } catch (error: Exception) {
            notify("JARVIS scheduled task failed", error.message ?: "The action could not be completed.")
            return Result.success()
        } finally {
            NativeScheduledAutomationStore.remove(applicationContext, id)
        }
    }

    private fun notify(title: String, message: String) {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "JARVIS scheduled tasks", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val launchIntent = applicationContext.packageManager.getLaunchIntentForPackage(applicationContext.packageName)
        val pending = launchIntent?.let {
            PendingIntent.getActivity(
                applicationContext,
                idFor(title, message),
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(message.take(180))
            .setStyle(NotificationCompat.BigTextStyle().bigText(message.take(1800)))
            .setAutoCancel(true)
            .apply { if (pending != null) setContentIntent(pending) }
            .build()
        runCatching { manager.notify(idFor(title, message), notification) }
    }

    private fun idFor(title: String, message: String): Int =
        (title + message).hashCode().let { if (it == Int.MIN_VALUE) 1 else kotlin.math.abs(it) }

    companion object {
        const val KEY_ID = "task_id"
        const val KEY_COMMAND = "command"
        const val KEY_LABEL = "label"
        private const val CHANNEL_ID = "jarvis_scheduled_tasks"
    }
}
