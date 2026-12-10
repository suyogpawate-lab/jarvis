package com.example.whatsapp

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Transport engine for WhatsApp Auto-Reply (all zero-Termux).
 */
enum class WhatsAppTransportMode(
    val key: String,
    val displayName: String,
    val summary: String
) {
    AUTO_NATIVE(
        key = "native",
        displayName = "Embedded Baileys (Private)",
        summary = "Baileys linked-device session runs inside JARVIS; no Termux or external bridge"
    ),
    BAILEYS_BRIDGE(
        key = "baileys",
        displayName = "Baileys Bridge",
        summary = "Direct WebSocket/HTTP Baileys bridge (Linked Devices QR / 8-digit pairing code, zero Termux)"
    ),
    DUAL(
        key = "dual",
        displayName = "Baileys + Fallback",
        summary = "Uses Baileys Bridge when connected, automatically falls back to On-Device Direct"
    );

    companion object {
        fun fromKey(raw: String?): WhatsAppTransportMode =
            entries.firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) } ?: AUTO_NATIVE
    }
}

/**
 * Reason why JARVIS paused an automatic WhatsApp reply and asked the user first.
 */
enum class WhatsAppReviewCategory(val badge: String) {
    CONSENT_NEEDED("CONSENT NEEDED"),
    USER_REQUIRED("YOU ARE NEEDED"),
    MISSING_CONTEXT("NEEDS CONTEXT"),
    SENSITIVE("SENSITIVE"),
    GROUP_CONFIRM("GROUP REVIEW");

    companion object {
        fun fromWire(raw: String?): WhatsAppReviewCategory = when (raw?.trim()?.uppercase(Locale.US)) {
            "CONSENT_NEEDED", "CONSENT", "APPROVAL", "COMMITMENT" -> CONSENT_NEEDED
            "USER_REQUIRED", "EXPLICIT_USER", "OWNER_REQUIRED", "PERSONAL" -> USER_REQUIRED
            "MISSING_CONTEXT", "NO_CONTEXT", "UNKNOWN_CONTEXT" -> MISSING_CONTEXT
            "SENSITIVE", "FINANCIAL", "SECURITY" -> SENSITIVE
            "GROUP_CONFIRM" -> GROUP_CONFIRM
            else -> CONSENT_NEEDED
        }
    }
}

/**
 * Exact 5 message style profiles from `suyogpawate-lab/jarvis/messaging/style_profile.py`.
 */
enum class WhatsAppMessageStyle(
    val key: String,
    val displayName: String,
    val promptRule: String
) {
    MIRROR(
        key = "mirror",
        displayName = "Mirror",
        promptRule = "Naturally mirror the account owner's usual wording and energy without copying every typo."
    ),
    CASUAL(
        key = "casual",
        displayName = "Casual",
        promptRule = "Use relaxed, natural, concise everyday language."
    ),
    GENZ(
        key = "genz",
        displayName = "Gen Z",
        promptRule = "Use contemporary Gen Z casual wording only when it fits the recipient and situation; do not force slang into every sentence."
    ),
    FRIENDLY(
        key = "friendly",
        displayName = "Friendly",
        promptRule = "Use warm, approachable, clear wording without excessive slang."
    ),
    FORMAL(
        key = "formal",
        displayName = "Formal",
        promptRule = "Use professional, respectful, grammatically clear language and avoid slang or emojis unless explicitly requested."
    );

    companion object {
        fun fromKey(raw: String?): WhatsAppMessageStyle =
            entries.firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) } ?: MIRROR
    }
}

data class WhatsAppAutoReplyConfig(
    val enabled: Boolean = false,
    val transportMode: WhatsAppTransportMode = WhatsAppTransportMode.AUTO_NATIVE,
    val baileysBridgeUrl: String = "",
    val dmAutoReplyEnabled: Boolean = true,
    val selectedGroupsEnabled: Boolean = false,
    val askUserOnConsentAndNeed: Boolean = true,
    val confirmGroupBeforeSend: Boolean = false,
    val requireSensitiveReview: Boolean = true,
    val selectedGroups: List<String> = emptyList(),
    val ownerName: String = "JARVIS",
    val messageStyle: WhatsAppMessageStyle = WhatsAppMessageStyle.MIRROR,
    val languagePreference: String = "match",
    val styleExamples: String = "",
    val hourlyReplyCap: Int = 25,
    val useLocalRag: Boolean = true
) {
    fun isGroupAllowed(groupTitle: String): Boolean {
        val needle = groupTitle.trim().lowercase(Locale.US)
        if (needle.isEmpty()) return false
        return selectedGroups.any { allowed ->
            val clean = allowed.trim().lowercase(Locale.US)
            clean.isNotEmpty() && (clean == needle || needle.contains(clean) || clean.contains(needle))
        }
    }

    fun buildStyleInstructions(): String {
        val langRule = if (languagePreference.lowercase(Locale.US) in setOf("match", "auto", "same", "")) {
            "Use the language the other person and owner use in the conversation."
        } else {
            "Prefer this language: $languagePreference. If the conversation clearly uses another language, follow that context."
        }
        val examplesClean = styleExamples.replace(Regex("""[\r\n]+"""), " ").trim().take(400)
        val examplesRule = if (examplesClean.isNotEmpty()) {
            "Owner-provided style examples (style reference only; do not copy blindly): $examplesClean "
        } else {
            ""
        }
        return "MESSAGE STYLE PROFILE: ${messageStyle.promptRule} $langRule $examplesRule" +
            "CONTEXTUAL FORMALITY OVERRIDE: If the recipient or context indicates a teacher, employer, official, " +
            "apology, complaint, application, or serious/professional matter, switch to formal respectful language " +
            "even when the saved default is casual or Gen Z. Keep meaning and facts unchanged; never invent commitments."
    }
}

data class WhatsAppContextTurn(
    val sender: String,
    val text: String,
    val isOutgoing: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis()
)

data class BaileysBridgeStatus(
    val serviceRunning: Boolean = false,
    val connected: Boolean = false,
    val linkedAccount: String = "",
    val pairingCode: String = "",
    val qrRaw: String = "",
    val statusMessage: String = "Not connected",
    val lastSyncedMs: Long = 0L,
    val socketReady: Boolean = false
)

data class PendingWhatsAppReply(
    val id: String,
    val chatKey: String = "",
    val chatTitle: String,
    val senderName: String,
    val isGroup: Boolean,
    val incomingText: String,
    val draftReply: String,
    val reason: String,
    val category: WhatsAppReviewCategory = WhatsAppReviewCategory.CONSENT_NEEDED,
    val questionForUser: String = "",
    val contextPreview: String = "",
    val timestampMs: Long,
    val replyAction: NotificationCompat.Action? = null,
    val baileysJid: String = ""
)

data class WhatsAppActivityEntry(
    val id: Long,
    val timestampMs: Long,
    val chatTitle: String,
    val senderName: String,
    val isGroup: Boolean,
    val incomingText: String,
    val replyText: String,
    val status: String
)

/**
 * Shared process-wide store & bus synchronizing [JarvisWhatsAppListenerService],
 * [JarvisWhatsAppBridgeService] (Baileys), [JarvisWhatsAppAlertNotifier], and the JARVIS UI.
 */
object WhatsAppAutoReplyBus {

    private const val PREFS_NAME = "jarvis_whatsapp_autoreply_prefs"
    private const val KEY_CONFIG_JSON = "config_json"
    private const val KEY_CHAT_HISTORY_JSON = "chat_history_json"
    private const val MAX_CHATS_PERSISTED = 35
    private const val MAX_TURNS_PER_CHAT = 16
    private val activityIdSeq = AtomicLong(1L)

    @Volatile
    private var loadedFromDisk = false

    @Volatile
    private var historyLoadedFromDisk = false

    private val persistedChatHistory = ConcurrentHashMap<String, MutableList<WhatsAppContextTurn>>()

    data class CachedReplyHandle(
        val chatTitle: String,
        val senderName: String,
        val action: NotificationCompat.Action,
        val cachedAtMs: Long,
        val isGroup: Boolean = false
    )

    private val cachedReplyHandles = ConcurrentHashMap<String, CachedReplyHandle>()
    private val cachedBaileysJids = ConcurrentHashMap<String, Pair<String, String>>() // normalizedName -> (displayName, jid)

    private val _config = MutableStateFlow(WhatsAppAutoReplyConfig())
    val configFlow: StateFlow<WhatsAppAutoReplyConfig> = _config.asStateFlow()

    private val _isListenerConnected = MutableStateFlow(false)
    val isListenerConnected: StateFlow<Boolean> = _isListenerConnected.asStateFlow()

    private val _baileysStatus = MutableStateFlow(BaileysBridgeStatus())
    val baileysStatus: StateFlow<BaileysBridgeStatus> = _baileysStatus.asStateFlow()

    private val _discoveredGroups = MutableStateFlow<List<String>>(emptyList())
    val discoveredGroups: StateFlow<List<String>> = _discoveredGroups.asStateFlow()

    private val _pendingReplies = MutableStateFlow<List<PendingWhatsAppReply>>(emptyList())
    val pendingReplies: StateFlow<List<PendingWhatsAppReply>> = _pendingReplies.asStateFlow()

    private val _userAlerts = MutableSharedFlow<PendingWhatsAppReply>(extraBufferCapacity = 16)
    val userAlerts: SharedFlow<PendingWhatsAppReply> = _userAlerts.asSharedFlow()

    private val _activityLog = MutableStateFlow<List<WhatsAppActivityEntry>>(emptyList())
    val activityLog: StateFlow<List<WhatsAppActivityEntry>> = _activityLog.asStateFlow()

    fun ensureLoaded(context: Context): WhatsAppAutoReplyConfig {
        if (loadedFromDisk) return _config.value
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CONFIG_JSON, null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val obj = JSONObject(raw)
                val groupsArr = obj.optJSONArray("selectedGroups") ?: JSONArray()
                val groups = (0 until groupsArr.length())
                    .map { groupsArr.optString(it).trim() }
                    .filter { it.isNotEmpty() }
                _config.value = WhatsAppAutoReplyConfig(
                    enabled = obj.optBoolean("enabled", false),
                    transportMode = WhatsAppTransportMode.fromKey(obj.optString("transportMode", "native")),
                    baileysBridgeUrl = obj.optString("baileysBridgeUrl", "").trim(),
                    dmAutoReplyEnabled = obj.optBoolean("dmAutoReplyEnabled", true),
                    selectedGroupsEnabled = obj.optBoolean("selectedGroupsEnabled", false),
                    askUserOnConsentAndNeed = obj.optBoolean("askUserOnConsentAndNeed", true),
                    confirmGroupBeforeSend = obj.optBoolean("confirmGroupBeforeSend", false),
                    requireSensitiveReview = obj.optBoolean("requireSensitiveReview", true),
                    selectedGroups = groups,
                    ownerName = obj.optString("ownerName", "JARVIS").ifBlank { "JARVIS" },
                    messageStyle = WhatsAppMessageStyle.fromKey(obj.optString("messageStyle", "mirror")),
                    languagePreference = obj.optString("languagePreference", "match").ifBlank { "match" },
                    styleExamples = obj.optString("styleExamples", ""),
                    hourlyReplyCap = obj.optInt("hourlyReplyCap", 25).coerceIn(1, 120),
                    useLocalRag = obj.optBoolean("useLocalRag", true)
                )
            }
        }
        loadedFromDisk = true
        return _config.value
    }

    fun updateConfig(context: Context, transform: (WhatsAppAutoReplyConfig) -> WhatsAppAutoReplyConfig) {
        ensureLoaded(context)
        val updated = transform(_config.value)
        _config.value = updated
        persistConfig(context, updated)
    }

    private fun persistConfig(context: Context, cfg: WhatsAppAutoReplyConfig) {
        val groupsArr = JSONArray()
        cfg.selectedGroups.forEach { groupsArr.put(it) }
        val obj = JSONObject()
            .put("enabled", cfg.enabled)
            .put("transportMode", cfg.transportMode.key)
            .put("baileysBridgeUrl", cfg.baileysBridgeUrl)
            .put("dmAutoReplyEnabled", cfg.dmAutoReplyEnabled)
            .put("selectedGroupsEnabled", cfg.selectedGroupsEnabled)
            .put("askUserOnConsentAndNeed", cfg.askUserOnConsentAndNeed)
            .put("confirmGroupBeforeSend", cfg.confirmGroupBeforeSend)
            .put("requireSensitiveReview", cfg.requireSensitiveReview)
            .put("selectedGroups", groupsArr)
            .put("ownerName", cfg.ownerName)
            .put("messageStyle", cfg.messageStyle.key)
            .put("languagePreference", cfg.languagePreference)
            .put("styleExamples", cfg.styleExamples)
            .put("hourlyReplyCap", cfg.hourlyReplyCap)
            .put("useLocalRag", cfg.useLocalRag)

        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CONFIG_JSON, obj.toString())
            .apply()
    }

    // -------------------------------------------------------------------------
    // Persistent Per-Chat Context Store (prevents context-less replies)
    // -------------------------------------------------------------------------

    fun ensureChatHistoryLoaded(context: Context) {
        if (historyLoadedFromDisk) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CHAT_HISTORY_JSON, null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val root = JSONObject(raw)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val chatKey = keys.next()
                    val arr = root.optJSONArray(chatKey) ?: continue
                    val list = mutableListOf<WhatsAppContextTurn>()
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val txt = item.optString("text").trim()
                        if (txt.isEmpty()) continue
                        list.add(
                            WhatsAppContextTurn(
                                sender = item.optString("sender", "Contact"),
                                text = txt,
                                isOutgoing = item.optBoolean("out", false),
                                timestampMs = item.optLong("ts", 0L)
                            )
                        )
                    }
                    if (list.isNotEmpty()) {
                        persistedChatHistory[chatKey] = list
                    }
                }
            }
        }
        historyLoadedFromDisk = true
    }

    fun mergeChatTurns(context: Context, chatKey: String, turns: List<WhatsAppContextTurn>) {
        if (chatKey.isBlank() || turns.isEmpty()) return
        ensureChatHistoryLoaded(context)
        val list = persistedChatHistory.computeIfAbsent(chatKey) { mutableListOf() }
        var changed = false
        synchronized(list) {
            for (turn in turns) {
                val cleanText = turn.text.trim()
                if (cleanText.isEmpty()) continue
                val duplicateNearEnd = list.takeLast(4).any { existing ->
                    existing.sender.equals(turn.sender, ignoreCase = true) &&
                        existing.text.equals(cleanText, ignoreCase = true)
                }
                if (!duplicateNearEnd) {
                    list.add(turn.copy(text = cleanText))
                    changed = true
                }
            }
            while (list.size > MAX_TURNS_PER_CHAT) {
                list.removeAt(0)
            }
        }
        if (changed) {
            persistChatHistory(context)
        }
    }

    fun getChatHistory(context: Context, chatKey: String): List<WhatsAppContextTurn> {
        ensureChatHistoryLoaded(context)
        val list = persistedChatHistory[chatKey] ?: return emptyList()
        return synchronized(list) { list.toList() }
    }

    private fun persistChatHistory(context: Context) {
        runCatching {
            val entries = persistedChatHistory.entries
                .sortedByDescending { entry -> synchronized(entry.value) { entry.value.lastOrNull()?.timestampMs ?: 0L } }
                .take(MAX_CHATS_PERSISTED)
            val root = JSONObject()
            for ((chatKey, list) in entries) {
                val arr = JSONArray()
                synchronized(list) {
                    list.takeLast(MAX_TURNS_PER_CHAT).forEach { turn ->
                        arr.put(
                            JSONObject()
                                .put("sender", turn.sender.take(60))
                                .put("text", turn.text.take(400))
                                .put("out", turn.isOutgoing)
                                .put("ts", turn.timestampMs)
                        )
                    }
                }
                root.put(chatKey, arr)
            }
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_CHAT_HISTORY_JSON, root.toString())
                .apply()
        }
    }

    fun cacheLiveReplyAction(
        chatTitle: String,
        senderName: String,
        action: NotificationCompat.Action,
        isGroup: Boolean = false
    ) {
        val key = chatTitle.trim().lowercase(Locale.US)
        if (key.isEmpty()) return
        val handle = CachedReplyHandle(
            chatTitle = chatTitle.trim(),
            senderName = senderName.trim(),
            action = action,
            cachedAtMs = System.currentTimeMillis(),
            isGroup = isGroup
        )
        cachedReplyHandles[key] = handle
        if (cachedReplyHandles.size > 40) {
            val oldest = cachedReplyHandles.entries.minByOrNull { it.value.cachedAtMs }?.key
            if (oldest != null) cachedReplyHandles.remove(oldest)
        }
    }

    fun findCachedReplyAction(query: String): CachedReplyHandle? {
        val needle = query.trim().lowercase(Locale.US)
        if (needle.isEmpty()) return null
        val now = System.currentTimeMillis()
        val maxAgeMs = 2L * 60L * 60L * 1000L // 2 hours
        val valid = cachedReplyHandles.values.filter { now - it.cachedAtMs <= maxAgeMs }
        return valid.firstOrNull { it.chatTitle.equals(needle, ignoreCase = true) || it.senderName.equals(needle, ignoreCase = true) }
            ?: valid.firstOrNull { it.chatTitle.lowercase(Locale.US).startsWith(needle) || it.senderName.lowercase(Locale.US).startsWith(needle) }
            ?: valid.firstOrNull { it.chatTitle.lowercase(Locale.US).contains(needle) || it.senderName.lowercase(Locale.US).contains(needle) }
    }

    fun cacheBaileysChatJid(displayName: String, jid: String) {
        val cleanName = displayName.trim()
        val cleanJid = jid.trim()
        if (cleanName.isEmpty() || cleanJid.isEmpty()) return
        cachedBaileysJids[cleanName.lowercase(Locale.US)] = cleanName to cleanJid
    }

    fun findCachedBaileysJid(query: String): Pair<String, String>? {
        val needle = query.trim().lowercase(Locale.US)
        if (needle.isEmpty()) return null
        cachedBaileysJids[needle]?.let { return it }
        return cachedBaileysJids.entries.firstOrNull { it.key.startsWith(needle) }?.value
            ?: cachedBaileysJids.entries.firstOrNull { it.key.contains(needle) || needle.contains(it.key) }?.value
    }

    fun setListenerConnected(connected: Boolean) {
        _isListenerConnected.value = connected
    }

    fun updateBaileysStatus(transform: (BaileysBridgeStatus) -> BaileysBridgeStatus) {
        _baileysStatus.update(transform)
    }

    fun recordDiscoveredGroup(groupName: String) {
        val clean = groupName.trim()
        if (clean.isEmpty()) return
        _discoveredGroups.update { cur ->
            if (cur.any { it.equals(clean, ignoreCase = true) }) cur else (listOf(clean) + cur).take(40)
        }
    }

    fun recordDiscoveredGroups(names: List<String>) {
        names.forEach { recordDiscoveredGroup(it) }
    }

    fun enqueuePendingReply(pending: PendingWhatsAppReply) {
        _pendingReplies.update { cur -> (listOf(pending) + cur.filterNot { it.id == pending.id }).take(20) }
        _userAlerts.tryEmit(pending)
    }

    fun removePendingReply(pendingId: String): PendingWhatsAppReply? {
        val item = _pendingReplies.value.firstOrNull { it.id == pendingId } ?: return null
        _pendingReplies.update { cur -> cur.filterNot { it.id == pendingId } }
        return item
    }

    fun approvePendingReply(
        context: Context,
        pendingId: String,
        customReplyText: String? = null
    ): Result<String> {
        val item = _pendingReplies.value.firstOrNull { it.id == pendingId }
            ?: return Result.failure(IllegalStateException("Pending reply was already resolved."))
        val finalReply = customReplyText?.trim()?.takeIf { it.isNotBlank() } ?: item.draftReply.trim()
        if (finalReply.isBlank()) {
            return Result.failure(IllegalStateException("Enter what you want JARVIS to reply first."))
        }
        val action = item.replyAction
            ?: return Result.failure(IllegalStateException("WhatsApp notification reply handle expired — open WhatsApp to reply directly."))
        val sent = sendDirectReply(context, action, finalReply)
        return if (sent) {
            _pendingReplies.update { cur -> cur.filterNot { it.id == pendingId } }
            val cfg = ensureLoaded(context)
            mergeChatTurns(
                context,
                item.chatKey.ifBlank { item.chatTitle },
                listOf(
                    WhatsAppContextTurn(
                        sender = cfg.ownerName,
                        text = finalReply,
                        isOutgoing = true,
                        timestampMs = System.currentTimeMillis()
                    )
                )
            )
            appendActivity(
                chatTitle = item.chatTitle,
                senderName = item.senderName,
                isGroup = item.isGroup,
                incomingText = item.incomingText,
                replyText = finalReply,
                status = if (item.isGroup) "REPLIED_GROUP" else "REPLIED_DM"
            )
            JarvisWhatsAppAlertNotifier.cancelAlert(context, pendingId)
            Result.success("Sent reply to ${item.chatTitle}: \"$finalReply\"")
        } else {
            Result.failure(IllegalStateException("Failed to dispatch WhatsApp RemoteInput reply."))
        }
    }

    fun dismissPendingReply(context: Context? = null, pendingId: String) {
        val item = _pendingReplies.value.firstOrNull { it.id == pendingId }
        _pendingReplies.update { cur -> cur.filterNot { it.id == pendingId } }
        if (context != null) {
            JarvisWhatsAppAlertNotifier.cancelAlert(context, pendingId)
        }
        if (item != null) {
            appendActivity(
                chatTitle = item.chatTitle,
                senderName = item.senderName,
                isGroup = item.isGroup,
                incomingText = item.incomingText,
                replyText = "(Owner will handle manually)",
                status = "SKIPPED_OWNER"
            )
        }
    }

    fun appendActivity(
        chatTitle: String,
        senderName: String,
        isGroup: Boolean,
        incomingText: String,
        replyText: String,
        status: String
    ) {
        val entry = WhatsAppActivityEntry(
            id = activityIdSeq.incrementAndGet(),
            timestampMs = System.currentTimeMillis(),
            chatTitle = chatTitle,
            senderName = senderName,
            isGroup = isGroup,
            incomingText = incomingText,
            replyText = replyText,
            status = status
        )
        _activityLog.update { cur -> (listOf(entry) + cur).take(60) }
    }

    fun clearActivity() {
        _activityLog.value = emptyList()
    }

    fun isNotificationAccessGranted(context: Context): Boolean {
        val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
        val expected = ComponentName(context, JarvisWhatsAppListenerService::class.java).flattenToString()
        val shortName = ComponentName(context, JarvisWhatsAppListenerService::class.java).flattenToShortString()
        return flat.contains(expected) || flat.contains(shortName)
    }

    fun buildNotificationListenerSettingsIntent(): Intent =
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * Finds the best direct-reply [NotificationCompat.Action] across BOTH standard notification
     * actions and WearableExtender actions (fixes missed WhatsApp replies on modern Android OEMs).
     */
    fun extractReplyAction(notification: Notification): NotificationCompat.Action? {
        val count = NotificationCompat.getActionCount(notification)
        for (i in 0 until count) {
            val action = NotificationCompat.getAction(notification, i) ?: continue
            val inputs = action.remoteInputs
            if (inputs != null && inputs.isNotEmpty() && action.actionIntent != null) {
                return action
            }
        }
        val wearableActions = NotificationCompat.WearableExtender(notification).actions
        for (action in wearableActions) {
            val inputs = action.remoteInputs
            if (inputs != null && inputs.isNotEmpty() && action.actionIntent != null) {
                return action
            }
        }
        return null
    }

    /**
     * Dispatches a reply directly and automatically into WhatsApp via Android RemoteInput.
     */
    fun sendDirectReply(context: Context, action: NotificationCompat.Action, replyText: String): Boolean {
        val remoteInputs = action.remoteInputs ?: return false
        val replyInput = remoteInputs.firstOrNull() ?: return false
        val pendingIntent = action.actionIntent ?: return false
        return runCatching {
            val fillIntent = Intent()
            val bundle = Bundle().apply {
                putCharSequence(replyInput.resultKey, replyText)
            }
            RemoteInput.addResultsToIntent(remoteInputs, fillIntent, bundle)
            pendingIntent.send(context, 0, fillIntent)
            true
        }.getOrDefault(false)
    }
}
