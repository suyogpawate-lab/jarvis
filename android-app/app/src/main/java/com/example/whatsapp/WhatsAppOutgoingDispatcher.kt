package com.example.whatsapp

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import com.example.data.ProviderSecretStore
import com.example.model.MemoryFact
import java.util.Locale

data class PendingGroupSend(
    val displayName: String,
    val jid: String,
    val message: String,
    val remoteInputAction: NotificationCompat.Action? = null
)

sealed interface WhatsAppOutgoingResult {
    data object NotMatched : WhatsAppOutgoingResult
    data class ConfirmationRequired(val pending: PendingGroupSend) : WhatsAppOutgoingResult
    data class Handled(
        val reply: String,
        val logDetail: String
    ) : WhatsAppOutgoingResult
}

/**
 * Smart outgoing WhatsApp dispatcher when the user asks JARVIS to WhatsApp someone
 * (e.g. "WhatsApp Rahul saying I'll be late", "Send a WhatsApp message to Mom that I reached",
 * "Message +919876543210 on WhatsApp hey").
 *
 * Resolution & send priority (zero Termux required):
 *  1. Direct Baileys Bridge send (automatic, no UI needed) if bridge URL is configured & recipient resolves to a JID
 *  2. Direct on-device RemoteInput send (automatic, no UI needed) if the recipient has a recent active WhatsApp notification
 *  3. Deep-link `https://wa.me/<digits>?text=...` if recipient is a phone number or saved in JARVIS permanent memories
 *  4. WhatsApp `ACTION_SEND` pre-filled with the message text if recipient name is not yet known
 */
class WhatsAppOutgoingDispatcher(
    private val context: Context,
    private val secretStore: ProviderSecretStore
) {
    private val bridgeClient = JarvisBaileysBridgeClient()

    data class ParsedOutgoingRequest(
        val recipient: String,
        val message: String
    )

    suspend fun tryHandleOutgoingCommand(
        rawInput: String,
        memories: List<MemoryFact>
    ): WhatsAppOutgoingResult {
        val trimmed = rawInput.trim()
        val parsed = parseCommand(trimmed) ?: run {
            // Catch "whatsapp Rahul" or "send whatsapp to Rahul" without a message body
            val missingMsg = parseMissingMessagePrompt(trimmed)
            if (missingMsg != null) {
                return WhatsAppOutgoingResult.Handled(
                    reply = "What message would you like me to send to $missingMsg on WhatsApp? Say \"WhatsApp $missingMsg saying <your message>\".",
                    logDetail = "WhatsApp outgoing prompted for message body -> $missingMsg"
                )
            }
            return WhatsAppOutgoingResult.NotMatched
        }

        val recipientRaw = parsed.recipient.trim()
        val message = parsed.message.trim().trim('"', '\'')
        if (recipientRaw.isEmpty() || message.isEmpty()) {
            return WhatsAppOutgoingResult.NotMatched
        }

        val cfg = WhatsAppAutoReplyBus.ensureLoaded(context)
        val directDigits = extractPurePhoneDigits(recipientRaw)
        val memoryPhone = if (directDigits == null) {
            findPhoneInMemories(recipientRaw, memories)
        } else {
            null
        }
        val resolvedDigits = directDigits ?: memoryPhone

        // 1. Direct Baileys Bridge dispatch (fully automatic, zero UI interruption)
        if (cfg.baileysBridgeUrl.isNotBlank()) {
            val token = secretStore.getBaileysBridgeToken()
            val baileysTarget: Pair<String, String>? = when {
                resolvedDigits != null -> recipientRaw to "${resolvedDigits}@s.whatsapp.net"
                else -> WhatsAppAutoReplyBus.findCachedBaileysJid(recipientRaw)
                    ?: bridgeClient.findChatByName(cfg.baileysBridgeUrl, token, recipientRaw)
                        ?.let { it.name to it.jid }
            }

            if (baileysTarget != null) {
                val (displayName, jid) = baileysTarget
                // Match the CLI's YES/NO gate: never send to a WhatsApp group
                // merely because the model resolved a group JID.
                if (jid.endsWith("@g.us")) {
                    return WhatsAppOutgoingResult.ConfirmationRequired(
                        PendingGroupSend(displayName = displayName, jid = jid, message = message)
                    )
                }
                val sendRes = bridgeClient.sendMessage(
                    rawBaseUrl = cfg.baileysBridgeUrl,
                    authToken = token,
                    jid = jid,
                    text = message
                )
                if (sendRes.isSuccess) {
                    recordOutgoing(
                        chatKey = jid,
                        chatTitle = displayName,
                        ownerName = cfg.ownerName,
                        message = message,
                        isGroup = jid.endsWith("@g.us"),
                        status = "SENT_BAILEYS"
                    )
                    return WhatsAppOutgoingResult.Handled(
                        reply = "Sent on WhatsApp to $displayName: \"$message\"",
                        logDetail = "Baileys outgoing -> $displayName ($jid)"
                    )
                }
            }
        }

        // 2. Direct On-Device RemoteInput dispatch (fully automatic when chat has a live notification handle)
        val cachedHandle = WhatsAppAutoReplyBus.findCachedReplyAction(recipientRaw)
        if (cachedHandle != null) {
            if (cachedHandle.isGroup) {
                return WhatsAppOutgoingResult.ConfirmationRequired(
                    PendingGroupSend(
                        displayName = cachedHandle.chatTitle,
                        jid = "",
                        message = message,
                        remoteInputAction = cachedHandle.action
                    )
                )
            }
            val sent = WhatsAppAutoReplyBus.sendDirectReply(context, cachedHandle.action, message)
            if (sent) {
                recordOutgoing(
                    chatKey = cachedHandle.chatTitle,
                    chatTitle = cachedHandle.chatTitle,
                    ownerName = cfg.ownerName,
                    message = message,
                    isGroup = false,
                    status = "SENT_DIRECT"
                )
                return WhatsAppOutgoingResult.Handled(
                    reply = "Sent directly on WhatsApp to ${cachedHandle.chatTitle}: \"$message\"",
                    logDetail = "On-device RemoteInput outgoing -> ${cachedHandle.chatTitle}"
                )
            }
        }

        // 3. Direct wa.me deep link when phone number is provided or stored in permanent memory
        if (resolvedDigits != null) {
            val label = if (directDigits != null) "+$resolvedDigits" else "$recipientRaw (+$resolvedDigits)"
            val url = "https://wa.me/$resolvedDigits?text=${Uri.encode(message)}"
            val opened = launchIntentSafe(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            return if (opened) {
                recordOutgoing(
                    chatKey = recipientRaw,
                    chatTitle = recipientRaw,
                    ownerName = cfg.ownerName,
                    message = message,
                    isGroup = false,
                    status = "DRAFT_OPENED"
                )
                WhatsAppOutgoingResult.Handled(
                    reply = "Opened WhatsApp for $label with your message ready: \"$message\"",
                    logDetail = "ACTION_VIEW wa.me/$resolvedDigits"
                )
            } else {
                WhatsAppOutgoingResult.Handled(
                    reply = "Could not open WhatsApp for $label on this device.",
                    logDetail = "Failed wa.me launch for $resolvedDigits"
                )
            }
        }

        // 4. Fallback: open WhatsApp share/compose sheet pre-filled with the message
        val openedApp = launchWhatsAppTextShare(message)
        val tip = "Tip: say \"remember $recipientRaw's number is +...\" or link Baileys Bridge in Automate so I can send to $recipientRaw automatically next time."
        return if (openedApp) {
            WhatsAppOutgoingResult.Handled(
                reply = "Opened WhatsApp with your message ready for $recipientRaw: \"$message\". Pick $recipientRaw to send. $tip",
                logDetail = "WhatsApp ACTION_SEND fallback -> $recipientRaw"
            )
        } else {
            WhatsAppOutgoingResult.Handled(
                reply = "WhatsApp isn't installed or couldn't be opened. $tip",
                logDetail = "WhatsApp unavailable for outgoing -> $recipientRaw"
            )
        }
    }

    suspend fun confirmGroupSend(pending: PendingGroupSend): WhatsAppOutgoingResult.Handled {
        if (pending.jid.isBlank() && pending.remoteInputAction != null) {
            val sent = WhatsAppAutoReplyBus.sendDirectReply(context, pending.remoteInputAction, pending.message)
            return if (sent) {
                val cfg = WhatsAppAutoReplyBus.ensureLoaded(context)
                recordOutgoing(
                    chatKey = pending.displayName,
                    chatTitle = pending.displayName,
                    ownerName = cfg.ownerName,
                    message = pending.message,
                    isGroup = true,
                    status = "SENT_DIRECT_CONFIRMED"
                )
                WhatsAppOutgoingResult.Handled(
                    reply = "Sent the confirmed WhatsApp group message to " + pending.displayName + ": " + pending.message,
                    logDetail = "Confirmed notification group outgoing -> " + pending.displayName
                )
            } else {
                WhatsAppOutgoingResult.Handled(
                    reply = "I could not send the confirmed group message to " + pending.displayName + "; the notification reply action expired.",
                    logDetail = "Confirmed notification group send failed"
                )
            }
        }

        val cfg = WhatsAppAutoReplyBus.ensureLoaded(context)
        if (cfg.baileysBridgeUrl.isBlank()) {
            return WhatsAppOutgoingResult.Handled(
                reply = "The WhatsApp bridge is no longer connected. I did not send the group message.",
                logDetail = "Group send confirmation failed: bridge unavailable"
            )
        }
        val sendRes = bridgeClient.sendMessage(
            rawBaseUrl = cfg.baileysBridgeUrl,
            authToken = secretStore.getBaileysBridgeToken(),
            jid = pending.jid,
            text = pending.message
        )
        return if (sendRes.isSuccess) {
            recordOutgoing(
                chatKey = pending.jid,
                chatTitle = pending.displayName,
                ownerName = cfg.ownerName,
                message = pending.message,
                isGroup = true,
                status = "SENT_BAILEYS_CONFIRMED"
            )
            WhatsAppOutgoingResult.Handled(
                reply = "Sent the confirmed WhatsApp group message to ${pending.displayName}: \"${pending.message}\"",
                logDetail = "Confirmed Baileys group outgoing -> ${pending.displayName} (${pending.jid})"
            )
        } else {
            WhatsAppOutgoingResult.Handled(
                reply = "I could not send the confirmed group message: ${sendRes.exceptionOrNull()?.message ?: "bridge request failed"}.",
                logDetail = "Confirmed Baileys group send failed"
            )
        }
    }

    private fun recordOutgoing(
        chatKey: String,
        chatTitle: String,
        ownerName: String,
        message: String,
        isGroup: Boolean,
        status: String
    ) {
        WhatsAppAutoReplyBus.mergeChatTurns(
            context,
            chatKey,
            listOf(
                WhatsAppContextTurn(
                    sender = ownerName,
                    text = message,
                    isOutgoing = true,
                    timestampMs = System.currentTimeMillis()
                )
            )
        )
        WhatsAppAutoReplyBus.appendActivity(
            chatTitle = chatTitle,
            senderName = ownerName,
            isGroup = isGroup,
            incomingText = "(You asked JARVIS to send)",
            replyText = message,
            status = status
        )
    }

    private fun launchWhatsAppTextShare(message: String): Boolean {
        val packages = listOf("com.whatsapp", "com.whatsapp.w4b", null)
        for (pkg in packages) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, message)
                if (pkg != null) setPackage(pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (launchIntentSafe(intent)) return true
        }
        return false
    }

    private fun launchIntentSafe(intent: Intent): Boolean = runCatching {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    private fun extractPurePhoneDigits(raw: String): String? {
        val cleaned = raw.trim()
        if (!cleaned.matches(Regex("""^[+\d\s\-()]{7,20}$"""))) return null
        val digits = cleaned.filter(Char::isDigit)
        return if (digits.length in 7..15) digits else null
    }

    private fun findPhoneInMemories(recipient: String, memories: List<MemoryFact>): String? {
        val needle = recipient.trim().lowercase(Locale.US)
        if (needle.length < 2) return null
        val phoneRegex = Regex("""(?:\+?\d[\d\s\-()]{6,16}\d)""")
        for (entry in memories) {
            val lower = entry.text.lowercase(Locale.US)
            if (!lower.contains(needle)) continue
            val match = phoneRegex.find(entry.text) ?: continue
            val digits = match.value.filter(Char::isDigit)
            if (digits.length in 7..15) {
                return digits
            }
        }
        return null
    }

    private fun parseCommand(text: String): ParsedOutgoingRequest? {
        val clean = text.trim()
        val lower = clean.lowercase(Locale.US)
        if (!lower.contains("whatsapp")) return null
        // Don't hijack WhatsApp settings / auto-reply control questions
        if (lower.startsWith("open whatsapp") || lower.startsWith("launch whatsapp") ||
            lower.contains("auto reply") || lower.contains("auto-reply") ||
            lower.contains("baileys")
        ) {
            return null
        }

        // Pattern 1: "send (a) whatsapp (message) to <recipient> (saying|that|:|-) <message>"
        val sendToWithSep = Regex(
            """^(?:please\s+)?(?:send\s+(?:a\s+)?whatsapp(?:\s+message)?\s+to|whatsapp\s+(?:message\s+)?to|whatsapp)\s+(.+?)\s*(?:saying|that|:|-)\s+(.+)$""",
            RegexOption.IGNORE_CASE
        ).find(clean)
        if (sendToWithSep != null) {
            val recipient = cleanRecipient(sendToWithSep.groupValues[1])
            val msg = sendToWithSep.groupValues[2].trim()
            if (recipient.isNotEmpty() && msg.isNotEmpty()) {
                return ParsedOutgoingRequest(recipient, msg)
            }
        }

        // Pattern 2: "(message|text|ping|tell|dm) <recipient> on whatsapp (saying|that|:|-)? <message>"
        val onWhatsApp = Regex(
            """^(?:please\s+)?(?:message|text|ping|tell|dm)\s+(.+?)\s+on\s+whatsapp\s*(?:saying|that|:|-)?\s+(.+)$""",
            RegexOption.IGNORE_CASE
        ).find(clean)
        if (onWhatsApp != null) {
            val recipient = cleanRecipient(onWhatsApp.groupValues[1])
            val msg = onWhatsApp.groupValues[2].trim()
            if (recipient.isNotEmpty() && msg.isNotEmpty()) {
                return ParsedOutgoingRequest(recipient, msg)
            }
        }

        // Pattern 3: "send <message> to <recipient> on whatsapp"
        val sendMsgTo = Regex(
            """^(?:please\s+)?send\s+["']?(.+?)["']?\s+to\s+(.+?)\s+on\s+whatsapp$""",
            RegexOption.IGNORE_CASE
        ).find(clean)
        if (sendMsgTo != null) {
            val msg = sendMsgTo.groupValues[1].trim()
            val recipient = cleanRecipient(sendMsgTo.groupValues[2])
            if (recipient.isNotEmpty() && msg.isNotEmpty() && !msg.lowercase(Locale.US).startsWith("a whatsapp")) {
                return ParsedOutgoingRequest(recipient, msg)
            }
        }

        // Pattern 4: "whatsapp +919876543210 hey there" or "whatsapp Rahul hey there"
        val directPhone = Regex(
            """^(?:please\s+)?whatsapp\s+([+\d]{7,15})\s+(.+)$""",
            RegexOption.IGNORE_CASE
        ).find(clean)
        if (directPhone != null) {
            return ParsedOutgoingRequest(directPhone.groupValues[1].trim(), directPhone.groupValues[2].trim())
        }

        val directSingleName = Regex(
            """^(?:please\s+)?whatsapp\s+([A-Za-z][A-Za-z0-9_.-]{1,24})\s+(.+)$""",
            RegexOption.IGNORE_CASE
        ).find(clean)
        if (directSingleName != null) {
            val candidate = directSingleName.groupValues[1].trim()
            val msg = directSingleName.groupValues[2].trim()
            if (candidate.lowercase(Locale.US) !in NON_RECIPIENT_WORDS && msg.isNotEmpty()) {
                return ParsedOutgoingRequest(candidate, msg)
            }
        }

        return null
    }

    private fun parseMissingMessagePrompt(text: String): String? {
        val m = Regex(
            """^(?:please\s+)?(?:send\s+(?:a\s+)?whatsapp(?:\s+message)?\s+to|whatsapp|message\s+on\s+whatsapp\s+to)\s+([A-Za-z0-9+\s._-]{2,32})$""",
            RegexOption.IGNORE_CASE
        ).find(text.trim()) ?: return null
        val recipient = cleanRecipient(m.groupValues[1])
        if (recipient.isEmpty() || recipient.lowercase(Locale.US) in NON_RECIPIENT_WORDS) return null
        if (recipient.split(Regex("\\s+")).size > 3) return null
        return recipient
    }

    private fun cleanRecipient(raw: String): String =
        raw.trim()
            .removePrefix("to ")
            .removePrefix("my ")
            .trim(',', '.', ' ')

    companion object {
        private val NON_RECIPIENT_WORDS = setOf(
            "to", "message", "messages", "chat", "chats", "status", "settings",
            "bridge", "baileys", "group", "groups", "reply", "auto", "help"
        )
    }
}
