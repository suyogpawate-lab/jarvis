package com.example.integrations

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.ProviderSecretStore
import com.example.MainActivity
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * User-opt-in Gmail unread check. WorkManager runs no more often than every 15 minutes;
 * IMAP EXAMINE is read-only and this worker never marks messages as read or sends mail.
 */
class NativeDigitalLifeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val secrets = ProviderSecretStore(applicationContext)
        val email = secrets.getGmailAddress()
        if (email.isBlank() || secrets.getConnectorToken("google").isBlank()) return Result.success()
        val connector = AppConnectorsEngine(secrets)
        val summary = connector.gmailListMessages(query = "unread", limit = 8).fold(
            onSuccess = { it.summary },
            onFailure = { return Result.success() }
        )
        if (!Regex("(?m)^\\s*\\d+\\.").containsMatchIn(summary)) return Result.success()
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(summary.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val prefs = applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_LAST_DIGEST, "") == digest) return Result.success()
        if (!NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()) return Result.success()
        prefs.edit().putString(KEY_LAST_DIGEST, digest).apply()

        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL_ID, "JARVIS Gmail monitoring", NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = "Alerts when new unread Gmail messages are detected." })
        }
        val open = Intent(applicationContext, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        )
        val pending = PendingIntent.getActivity(
            applicationContext, 701, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(com.example.R.mipmap.ic_launcher)
            .setContentTitle("New unread Gmail")
            .setContentText("JARVIS found unread messages. Open the app to review them.")
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
        runCatching { NotificationManagerCompat.from(applicationContext).notify(NOTIFICATION_ID, notification) }
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "jarvis-gmail-digital-life"
        private const val PREFS = "jarvis_digital_life"
        private const val KEY_LAST_DIGEST = "last_unread_digest"
        private const val CHANNEL_ID = "jarvis_gmail_monitor"
        private const val NOTIFICATION_ID = 701

        fun enable(context: Context) {
            val request = PeriodicWorkRequestBuilder<NativeDigitalLifeWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request
            )
        }

        fun disable(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_LAST_DIGEST).apply()
        }
    }
}
