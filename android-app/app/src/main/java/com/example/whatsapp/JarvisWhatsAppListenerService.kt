package com.example.whatsapp

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val TAG = "JarvisWhatsAppListener"

/**
 * 100% automatic native Android WhatsApp Auto-Reply & Selected-Group Discussion service
 * (zero Termux, zero server, zero manual user clicks).
 *
 * Improvements:
 *  - Extracts RemoteInput Reply action from BOTH standard notification actions AND WearableExtender
 *  - Uses unified [WhatsAppReplyGenerator] shared with [JarvisWhatsAppBridgeService]
 *  - Automatically skips when Baileys Bridge is actively connected in DUAL/BAILEYS mode so it never double-replies
 */
class JarvisWhatsAppListenerService : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var replyGenerator: WhatsAppReplyGenerator

    override fun onCreate() {
        super.onCreate()
        replyGenerator = WhatsAppReplyGenerator(applicationContext)
        WhatsAppAutoReplyBus.ensureLoaded(applicationContext)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        WhatsAppAutoReplyBus.setListenerConnected(true)
        Log.i(TAG, "WhatsApp NotificationListener connected")
    }

    override fun onListenerDisconnected() {
        WhatsAppAutoReplyBus.setListenerConnected(false)
        Log.i(TAG, "WhatsApp NotificationListener disconnected")
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        WhatsAppAutoReplyBus.setListenerConnected(false)
        scope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        val pkg = sbn.packageName ?: return
        if (pkg !in WHATSAPP_PACKAGES) return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val config = WhatsAppAutoReplyBus.ensureLoaded(applicationContext)
        val parsed = parseWhatsAppNotification(notification) ?: return

        // Always record discovered group names so the user can 1-tap allowlist them
        if (parsed.isGroup) {
            WhatsAppAutoReplyBus.recordDiscoveredGroup(parsed.chatTitle)
        }

        val replyAction = WhatsAppAutoReplyBus.extractReplyAction(notification)
        if (replyAction != null) {
            WhatsAppAutoReplyBus.cacheLiveReplyAction(
                chatTitle = parsed.chatTitle,
                senderName = parsed.senderName,
                action = replyAction,
                isGroup = parsed.isGroup
            )
        }

        if (!config.enabled) return

        // Avoid double-replies when Baileys Bridge is handling WhatsApp directly
        if (config.transportMode == WhatsAppTransportMode.BAILEYS_BRIDGE) return
        if (config.transportMode == WhatsAppTransportMode.DUAL &&
            WhatsAppAutoReplyBus.baileysStatus.value.connected
        ) {
            return
        }

        if (replyAction == null) return

        val event = IncomingWhatsAppEvent(
            chatKey = parsed.chatTitle,
            chatTitle = parsed.chatTitle,
            senderName = parsed.senderName,
            messageText = parsed.messageText,
            isGroup = parsed.isGroup,
            sourceTag = "NATIVE",
            priorTurns = parsed.priorTurns
        )

        scope.launch {
            when (val decision = replyGenerator.evaluateAndDraft(event, config)) {
                is WhatsAppReplyDecision.Skip -> {
                    if (decision.status !in setOf("DUPLICATE", "ECHO", "SKIPPED_DM")) {
                        WhatsAppAutoReplyBus.appendActivity(
                            chatTitle = event.chatTitle,
                            senderName = event.senderName,
                            isGroup = event.isGroup,
                            incomingText = event.messageText,
                            replyText = decision.detail,
                            status = decision.status
                        )
                    }
                }

                is WhatsAppReplyDecision.QueueReview -> {
                    val reviewId = "wa_n_${System.currentTimeMillis()}_${event.chatTitle.hashCode()}"
                    val pending = PendingWhatsAppReply(
                        id = reviewId,
                        chatKey = event.chatKey,
                        chatTitle = event.chatTitle,
                        senderName = event.senderName,
                        isGroup = event.isGroup,
                        incomingText = event.messageText,
                        draftReply = decision.replyText,
                        reason = decision.reason,
                        category = decision.category,
                        questionForUser = decision.questionForUser,
                        contextPreview = decision.contextPreview,
                        timestampMs = System.currentTimeMillis(),
                        replyAction = replyAction
                    )
                    WhatsAppAutoReplyBus.enqueuePendingReply(pending)
                    JarvisWhatsAppAlertNotifier.notifyUserInputNeeded(applicationContext, pending)
                    WhatsAppAutoReplyBus.appendActivity(
                        chatTitle = event.chatTitle,
                        senderName = event.senderName,
                        isGroup = event.isGroup,
                        incomingText = event.messageText,
                        replyText = "[${decision.category.badge}] Asked user: ${decision.questionForUser}",
                        status = "PENDING_REVIEW"
                    )
                }

                is WhatsAppReplyDecision.SendNow -> {
                    val sent = WhatsAppAutoReplyBus.sendDirectReply(applicationContext, replyAction, decision.replyText)
                    if (sent) {
                        replyGenerator.recordSentReply(event, decision.replyText, config.ownerName)
                        WhatsAppAutoReplyBus.appendActivity(
                            chatTitle = event.chatTitle,
                            senderName = event.senderName,
                            isGroup = event.isGroup,
                            incomingText = event.messageText,
                            replyText = decision.replyText,
                            status = if (event.isGroup) "REPLIED_GROUP" else "REPLIED_DM"
                        )
                    } else {
                        WhatsAppAutoReplyBus.appendActivity(
                            chatTitle = event.chatTitle,
                            senderName = event.senderName,
                            isGroup = event.isGroup,
                            incomingText = event.messageText,
                            replyText = "Failed to dispatch WhatsApp RemoteInput reply.",
                            status = "ERROR"
                        )
                    }
                }
            }
        }
    }

    private data class ParsedWhatsAppMessage(
        val chatTitle: String,
        val senderName: String,
        val messageText: String,
        val isGroup: Boolean,
        val priorTurns: List<WhatsAppContextTurn>
    )

    private fun parseWhatsAppNotification(notification: Notification): ParsedWhatsAppMessage? {
        val extras = notification.extras ?: return null
        val messagingStyle = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)

        val extraIsGroup = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val rawConvTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim().orEmpty()
        val rawText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()

        val allStyleMessages = messagingStyle?.messages.orEmpty()
        // Pick the latest non-self message from MessagingStyle if present
        val lastIncomingIndex = allStyleMessages.indexOfLast { msg ->
            val sender = msg.person?.name?.toString()?.trim().orEmpty()
            !sender.equals("You", ignoreCase = true)
        }
        val lastIncoming = if (lastIncomingIndex >= 0) {
            allStyleMessages[lastIncomingIndex]
        } else {
            allStyleMessages.lastOrNull()
        }

        val messageText = (lastIncoming?.text?.toString()?.trim().orEmpty()).ifBlank { rawText }
        if (messageText.isBlank()) return null

        if (IGNORED_TEXT_PATTERNS.any { it.containsMatchIn(messageText) }) return null
        if (rawTitle.equals("WhatsApp", ignoreCase = true) || rawTitle.equals("WhatsApp Business", ignoreCase = true)) {
            return null
        }

        val isGroup = extraIsGroup ||
            (messagingStyle?.isGroupConversation == true) ||
            rawConvTitle.isNotBlank() ||
            (rawTitle.contains(":") && !rawTitle.startsWith("+"))

        val chatTitle: String
        val senderName: String
        if (isGroup) {
            chatTitle = when {
                rawConvTitle.isNotBlank() -> cleanGroupTitle(rawConvTitle)
                messagingStyle?.conversationTitle != null -> cleanGroupTitle(messagingStyle.conversationTitle.toString())
                rawTitle.contains(":") -> cleanGroupTitle(rawTitle.substringBefore(":"))
                else -> cleanGroupTitle(rawTitle)
            }
            senderName = when {
                lastIncoming?.person?.name != null -> lastIncoming.person!!.name.toString().trim()
                rawTitle.contains(":") -> rawTitle.substringAfter(":").trim()
                else -> "Member"
            }.ifBlank { "Member" }
        } else {
            chatTitle = cleanGroupTitle(rawTitle)
            senderName = (lastIncoming?.person?.name?.toString()?.trim()).takeIf { !it.isNullOrBlank() } ?: chatTitle
        }

        if (chatTitle.isBlank()) return null
        if (senderName.equals("You", ignoreCase = true)) return null

        // Extract all prior thread messages bundled inside MessagingStyle so JARVIS has real context
        val priorCount = if (lastIncomingIndex > 0) lastIncomingIndex else 0
        val priorTurns = if (priorCount > 0) {
            allStyleMessages.subList(0, priorCount).mapNotNull { msg ->
                val txt = msg.text?.toString()?.trim().orEmpty()
                if (txt.isBlank()) return@mapNotNull null
                val rawSender = msg.person?.name?.toString()?.trim().orEmpty()
                val isOut = rawSender.equals("You", ignoreCase = true)
                WhatsAppContextTurn(
                    sender = if (isOut) "You" else rawSender.ifBlank { senderName },
                    text = txt,
                    isOutgoing = isOut,
                    timestampMs = msg.timestamp
                )
            }
        } else {
            emptyList()
        }

        return ParsedWhatsAppMessage(
            chatTitle = chatTitle,
            senderName = senderName,
            messageText = messageText,
            isGroup = isGroup,
            priorTurns = priorTurns
        )
    }

    private fun cleanGroupTitle(raw: String): String =
        raw.replace(Regex("""\s*\(\d+\s+messages?\)\s*$""", RegexOption.IGNORE_CASE), "").trim()

    companion object {
        private val WHATSAPP_PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b")

        private val IGNORED_TEXT_PATTERNS = listOf(
            Regex("""^\d+\s+new\s+messages?$""", RegexOption.IGNORE_CASE),
            Regex("""^Checking for new messages""", RegexOption.IGNORE_CASE),
            Regex("""^Incoming (voice|video) call""", RegexOption.IGNORE_CASE),
            Regex("""^Missed (voice|video) call""", RegexOption.IGNORE_CASE),
            Regex("""^Ongoing (voice|video) call""", RegexOption.IGNORE_CASE),
            Regex("""^WhatsApp Web is currently active""", RegexOption.IGNORE_CASE),
            Regex("""^Backup in progress""", RegexOption.IGNORE_CASE)
        )
    }
}
