package com.example.whatsapp

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.example.MainActivity
import com.example.R
import com.example.data.ProviderSecretStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Proactively alerts the user whenever a WhatsApp message requires their consent,
 * missing context, or personal involvement — letting them type what to reply right from
 * the notification shade, tap to send JARVIS's draft, or handle it manually.
 */
object JarvisWhatsAppAlertNotifier {

    private const val CHANNEL_ID = "jarvis_whatsapp_user_input_channel"
    const val ACTION_SEND_CUSTOM = "com.example.whatsapp.ACTION_USER_CUSTOM_REPLY"
    const val ACTION_SEND_DRAFT = "com.example.whatsapp.ACTION_USER_APPROVE_DRAFT"
    const val ACTION_DISMISS = "com.example.whatsapp.ACTION_USER_DISMISS"
    const val EXTRA_PENDING_ID = "extra_pending_id"
    const val KEY_INLINE_USER_REPLY = "key_inline_user_reply"

    fun notifyUserInputNeeded(context: Context, pending: PendingWhatsAppReply) {
        val appCtx = context.applicationContext
        val nm = appCtx.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(nm)

        val notifId = notifIdFor(pending.id)
        val openIntent = Intent(appCtx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val openPi = PendingIntent.getActivity(
            appCtx,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val who = if (pending.isGroup) "${pending.senderName} (${pending.chatTitle})" else pending.chatTitle
        val title = "${pending.category.badge} · $who"
        val shortSummary = pending.questionForUser.ifBlank {
            "$who wrote: \"${pending.incomingText.take(100)}\" — What should I reply?"
        }

        val bigBody = buildString {
            append(shortSummary)
            append("\n\nMessage: \"").append(pending.incomingText.take(240)).append("\"")
            if (pending.contextPreview.isNotBlank()) {
                append("\n\nRecent context:\n").append(pending.contextPreview)
            }
            if (pending.draftReply.isNotBlank()) {
                append("\n\nSuggested draft: \"").append(pending.draftReply).append("\"")
            }
        }

        // Action 1: Inline RemoteInput ("Tell JARVIS Reply") right from notification shade
        val replyIntent = Intent(appCtx, JarvisWhatsAppAlertReceiver::class.java).apply {
            action = ACTION_SEND_CUSTOM
            putExtra(EXTRA_PENDING_ID, pending.id)
        }
        val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else {
            0
        }
        val replyPi = PendingIntent.getBroadcast(
            appCtx,
            notifId + 1,
            replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag
        )
        val remoteInput = RemoteInput.Builder(KEY_INLINE_USER_REPLY)
            .setLabel("What should JARVIS reply?")
            .build()
        val inlineReplyAction = NotificationCompat.Action.Builder(
            0,
            "Reply via JARVIS",
            replyPi
        ).addRemoteInput(remoteInput).build()

        // Action 3: Dismiss ("I'll Handle It")
        val dismissIntent = Intent(appCtx, JarvisWhatsAppAlertReceiver::class.java).apply {
            action = ACTION_DISMISS
            putExtra(EXTRA_PENDING_ID, pending.id)
        }
        val dismissPi = PendingIntent.getBroadcast(
            appCtx,
            notifId + 3,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(appCtx, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(shortSummary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigBody))
            .setContentIntent(openPi)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .addAction(inlineReplyAction)

        // Action 2: 1-tap Send Draft (only if JARVIS proposed a safe draft)
        if (pending.draftReply.isNotBlank()) {
            val draftIntent = Intent(appCtx, JarvisWhatsAppAlertReceiver::class.java).apply {
                action = ACTION_SEND_DRAFT
                putExtra(EXTRA_PENDING_ID, pending.id)
            }
            val draftPi = PendingIntent.getBroadcast(
                appCtx,
                notifId + 2,
                draftIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "Send Draft", draftPi)
        }

        builder.addAction(0, "I'll Handle It", dismissPi)

        runCatching { nm.notify(notifId, builder.build()) }
    }

    fun cancelAlert(context: Context, pendingId: String) {
        val nm = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.cancel(notifIdFor(pendingId)) }
    }

    private fun notifIdFor(pendingId: String): Int =
        5100 + (pendingId.hashCode() and 0x0FFF)

    private fun ensureChannel(nm: NotificationManager) {
        val existing = nm.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "JARVIS WhatsApp Input Requests",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Alerts you when a WhatsApp message requires your consent, missing context, or personal reply."
            enableVibration(true)
        }
        nm.createNotificationChannel(channel)
    }
}

/**
 * Internal non-exported receiver handling inline replies and 1-tap draft/dismiss actions
 * from [JarvisWhatsAppAlertNotifier] notifications.
 */
class JarvisWhatsAppAlertReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val pendingId = intent?.getStringExtra(JarvisWhatsAppAlertNotifier.EXTRA_PENDING_ID).orEmpty()
        if (pendingId.isBlank()) return

        when (intent?.action) {
            JarvisWhatsAppAlertNotifier.ACTION_DISMISS -> {
                WhatsAppAutoReplyBus.dismissPendingReply(context, pendingId)
            }

            JarvisWhatsAppAlertNotifier.ACTION_SEND_DRAFT -> {
                dispatchPendingReply(context, pendingId, customText = null)
            }

            JarvisWhatsAppAlertNotifier.ACTION_SEND_CUSTOM -> {
                val inputBundle = RemoteInput.getResultsFromIntent(intent)
                val typed = inputBundle?.getCharSequence(JarvisWhatsAppAlertNotifier.KEY_INLINE_USER_REPLY)
                    ?.toString()
                    ?.trim()
                if (!typed.isNullOrBlank()) {
                    dispatchPendingReply(context, pendingId, customText = typed)
                }
            }
        }
    }

    private fun dispatchPendingReply(context: Context, pendingId: String, customText: String?) {
        val pending = WhatsAppAutoReplyBus.pendingReplies.value.firstOrNull { it.id == pendingId } ?: return
        val finalReply = customText?.trim()?.takeIf { it.isNotBlank() } ?: pending.draftReply.trim()
        if (finalReply.isBlank()) return

        if (pending.baileysJid.isNotBlank()) {
            val goAsync = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val appCtx = context.applicationContext
                    val cfg = WhatsAppAutoReplyBus.ensureLoaded(appCtx)
                    val token = ProviderSecretStore(appCtx).getBaileysBridgeToken()
                    val res = JarvisBaileysBridgeClient().sendMessage(
                        rawBaseUrl = cfg.baileysBridgeUrl,
                        authToken = token,
                        jid = pending.baileysJid,
                        text = finalReply
                    )
                    res.onSuccess {
                        WhatsAppAutoReplyBus.removePendingReply(pendingId)
                        WhatsAppAutoReplyBus.mergeChatTurns(
                            appCtx,
                            pending.chatKey.ifBlank { pending.baileysJid },
                            listOf(
                                WhatsAppContextTurn(
                                    sender = cfg.ownerName,
                                    text = finalReply,
                                    isOutgoing = true,
                                    timestampMs = System.currentTimeMillis()
                                )
                            )
                        )
                        WhatsAppAutoReplyBus.appendActivity(
                            chatTitle = pending.chatTitle,
                            senderName = pending.senderName,
                            isGroup = pending.isGroup,
                            incomingText = pending.incomingText,
                            replyText = finalReply,
                            status = if (pending.isGroup) "REPLIED_BAILEYS_GRP" else "REPLIED_BAILEYS_DM"
                        )
                        JarvisWhatsAppAlertNotifier.cancelAlert(appCtx, pendingId)
                    }.onFailure { err ->
                        WhatsAppAutoReplyBus.appendActivity(
                            chatTitle = pending.chatTitle,
                            senderName = pending.senderName,
                            isGroup = pending.isGroup,
                            incomingText = pending.incomingText,
                            replyText = "Failed to send approved Baileys reply: ${err.message}",
                            status = "ERROR"
                        )
                    }
                } finally {
                    goAsync.finish()
                }
            }
        } else {
            WhatsAppAutoReplyBus.approvePendingReply(context.applicationContext, pendingId, finalReply)
        }
    }
}
