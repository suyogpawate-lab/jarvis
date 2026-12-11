package com.example.whatsapp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.ProviderSecretStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.WebSocket
import java.util.concurrent.ConcurrentHashMap

private const val BRIDGE_TAG = "JarvisBaileysService"
private const val BRIDGE_CHANNEL_ID = "jarvis_baileys_bridge_channel"
private const val BRIDGE_NOTIF_ID = 4208

/**
 * Persistent Android foreground service maintaining a direct Baileys Bridge WebSocket/HTTP
 * connection (zero Termux) so WhatsApp DMs and Selected Groups receive automatic AI replies 24/7
 * with zero user involvement.
 */
class JarvisWhatsAppBridgeService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var secretStore: ProviderSecretStore
    private lateinit var replyGenerator: WhatsAppReplyGenerator
    private val bridgeClient = JarvisBaileysBridgeClient()

    private var activeWebSocket: WebSocket? = null
    private var workerJob: Job? = null
    private val processedMsgIds = ConcurrentHashMap<String, Long>()
    private var lastPollTimestampMs = System.currentTimeMillis()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        secretStore = ProviderSecretStore(applicationContext)
        replyGenerator = WhatsAppReplyGenerator(applicationContext)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification("Connecting to Baileys WhatsApp Bridge…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(BRIDGE_NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(BRIDGE_NOTIF_ID, notification)
        }

        WhatsAppAutoReplyBus.updateBaileysStatus {
            it.copy(serviceRunning = true, statusMessage = "Connecting to Baileys Bridge…")
        }

        startBridgeLoop()
        return START_STICKY
    }

    private fun startBridgeLoop() {
        workerJob?.cancel()
        closeWebSocket()

        workerJob = scope.launch {
            var lastGroupRefreshMs = 0L
            while (isActive) {
                val cfg = WhatsAppAutoReplyBus.ensureLoaded(applicationContext)
                val useEmbedded = cfg.transportMode == WhatsAppTransportMode.AUTO_NATIVE ||
                    (cfg.transportMode == WhatsAppTransportMode.DUAL && cfg.baileysBridgeUrl.isBlank())
                val url = if (useEmbedded) "http://127.0.0.1:23841" else cfg.baileysBridgeUrl.trim()
                var token = secretStore.getBaileysBridgeToken()

                if (useEmbedded) {
                    val embedded = EmbeddedBaileysRuntime.start(applicationContext)
                    if (embedded.isFailure) {
                        val message = embedded.exceptionOrNull()?.message ?: "Embedded Baileys runtime could not start."
                        WhatsAppAutoReplyBus.updateBaileysStatus {
                            it.copy(serviceRunning = true, connected = false, statusMessage = message)
                        }
                        updateNotificationText(message)
                        delay(5_000L)
                        continue
                    }
                    // The embedded runtime may create the bridge token during start().
                    token = secretStore.getBaileysBridgeToken()
                }
                if (url.isBlank()) {
                    WhatsAppAutoReplyBus.updateBaileysStatus {
                        it.copy(
                            serviceRunning = true,
                            connected = false,
                            statusMessage = "Enter your Baileys Bridge URL in Automate → WhatsApp."
                        )
                    }
                    delay(5_000L)
                    continue
                }

                // 1. Check bridge status (linked account, QR, or pairing code)
                val statusRes = bridgeClient.fetchStatus(url, token)
                statusRes.onSuccess { status ->
                    WhatsAppAutoReplyBus.updateBaileysStatus { status.copy(serviceRunning = true) }
                    updateNotificationText(status.statusMessage)

                    // 2. Refresh joined WhatsApp groups list periodically for 1-tap allowlist
                    val now = System.currentTimeMillis()
                    if (status.connected && now - lastGroupRefreshMs > 45_000L) {
                        lastGroupRefreshMs = now
                        bridgeClient.fetchGroups(url, token).onSuccess { groups ->
                            WhatsAppAutoReplyBus.recordDiscoveredGroups(groups.map { it.name })
                        }
                    }

                    // 3. Keep real-time WebSocket open when connected
                    if (status.connected && activeWebSocket == null) {
                        activeWebSocket = bridgeClient.openEventWebSocket(
                            rawBaseUrl = url,
                            authToken = token,
                            onConnected = {
                                Log.i(BRIDGE_TAG, "Baileys WebSocket connected")
                            },
                            onMessage = { msg ->
                                scope.launch { handleIncomingBaileysMessage(msg, url, token) }
                            },
                            onStatusEvent = { obj ->
                                val qr = obj.optString("qr")
                                val code = obj.optString("pairingCode")
                                val isConn = obj.optBoolean("connected", status.connected)
                                WhatsAppAutoReplyBus.updateBaileysStatus { cur ->
                                    cur.copy(
                                        connected = isConn,
                                        qrRaw = if (qr.isNotBlank()) qr else cur.qrRaw,
                                        pairingCode = if (code.isNotBlank()) code else cur.pairingCode
                                    )
                                }
                            },
                            onClosed = {
                                activeWebSocket = null
                            }
                        )
                    }

                    // 4. Resilient HTTP message poll fallback (works even if bridge only exposes HTTP)
                    if (status.connected) {
                        bridgeClient.pollMessages(url, token, lastPollTimestampMs).onSuccess { msgs ->
                            if (msgs.isNotEmpty()) {
                                lastPollTimestampMs = (msgs.maxOfOrNull { it.timestampMs } ?: lastPollTimestampMs) + 1L
                                msgs.forEach { msg -> handleIncomingBaileysMessage(msg, url, token) }
                            }
                        }
                    }
                }.onFailure { err ->
                    closeWebSocket()
                    val msg = err.message ?: "Cannot reach Baileys Bridge"
                    WhatsAppAutoReplyBus.updateBaileysStatus {
                        it.copy(serviceRunning = true, connected = false, statusMessage = msg)
                    }
                    updateNotificationText(msg)
                }

                delay(3_500L)
            }
        }
    }

    private suspend fun handleIncomingBaileysMessage(
        msg: BaileysIncomingMessage,
        bridgeUrl: String,
        bridgeToken: String
    ) {
        if (msg.fromMe || msg.text.isBlank()) return
        val cfg = WhatsAppAutoReplyBus.ensureLoaded(applicationContext)
        if (!cfg.enabled) return

        val now = System.currentTimeMillis()
        if (processedMsgIds.putIfAbsent(msg.id, now) != null) return
        if (processedMsgIds.size > 400) {
            processedMsgIds.entries.removeIf { now - it.value > 600_000L }
        }

        val existingHistory = WhatsAppAutoReplyBus.getChatHistory(applicationContext, msg.jid)
        val seededTurns = if (existingHistory.isEmpty()) {
            bridgeClient.fetchChatHistory(bridgeUrl, bridgeToken, msg.jid, limit = 8)
                .filterNot { it.text.equals(msg.text, ignoreCase = true) }
        } else {
            emptyList()
        }

        val event = IncomingWhatsAppEvent(
            chatKey = msg.jid,
            chatTitle = msg.chatName,
            senderName = msg.senderName,
            messageText = msg.text,
            isGroup = msg.isGroup,
            jid = msg.jid,
            sourceTag = "BAILEYS",
            priorTurns = seededTurns
        )

        when (val decision = replyGenerator.evaluateAndDraft(event, cfg)) {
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
                bridgeClient.acknowledgeMessages(bridgeUrl, bridgeToken, listOf(msg.id))
            }

            is WhatsAppReplyDecision.QueueReview -> {
                val reviewId = "wa_b_${System.currentTimeMillis()}_${msg.jid.hashCode()}"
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
                    baileysJid = msg.jid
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
                bridgeClient.acknowledgeMessages(bridgeUrl, bridgeToken, listOf(msg.id))
            }

            is WhatsAppReplyDecision.SendNow -> {
                val sendRes = bridgeClient.sendMessage(bridgeUrl, bridgeToken, msg.jid, decision.replyText)
                sendRes.onSuccess {
                    replyGenerator.recordSentReply(event, decision.replyText, cfg.ownerName)
                    WhatsAppAutoReplyBus.appendActivity(
                        chatTitle = event.chatTitle,
                        senderName = event.senderName,
                        isGroup = event.isGroup,
                        incomingText = event.messageText,
                        replyText = decision.replyText,
                        status = if (event.isGroup) "REPLIED_BAILEYS_GRP" else "REPLIED_BAILEYS_DM"
                    )
                    bridgeClient.acknowledgeMessages(bridgeUrl, bridgeToken, listOf(msg.id))
                }.onFailure { err ->
                    processedMsgIds.remove(msg.id)
                    WhatsAppAutoReplyBus.appendActivity(
                        chatTitle = event.chatTitle,
                        senderName = event.senderName,
                        isGroup = event.isGroup,
                        incomingText = event.messageText,
                        replyText = "Baileys send failed: ${err.message}",
                        status = "ERROR"
                    )
                }
            }
        }
    }

    private fun closeWebSocket() {
        runCatching { activeWebSocket?.close(1000, "Restarting") }
        activeWebSocket = null
    }

    override fun onDestroy() {
        workerJob?.cancel()
        closeWebSocket()
        scope.cancel()
        WhatsAppAutoReplyBus.updateBaileysStatus {
            it.copy(serviceRunning = false, connected = false, statusMessage = "Stopped")
        }
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            BRIDGE_CHANNEL_ID,
            "JARVIS WhatsApp Baileys Bridge",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps automatic WhatsApp Baileys auto-reply running in the background."
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openPending = PendingIntent.getActivity(this, 42, openIntent, piFlags)
        val stopIntent = Intent(this, JarvisWhatsAppBridgeService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(this, 43, stopIntent, piFlags)

        return NotificationCompat.Builder(this, BRIDGE_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("JARVIS WhatsApp Auto-Reply")
            .setContentText(text)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "Stop Bridge", stopPending)
            .build()
    }

    private fun updateNotificationText(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(BRIDGE_NOTIF_ID, buildNotification(text))
    }

    companion object {
        const val ACTION_START = "com.example.whatsapp.ACTION_START_BAILEYS"
        const val ACTION_STOP = "com.example.whatsapp.ACTION_STOP_BAILEYS"

        fun start(context: Context) {
            val intent = Intent(context, JarvisWhatsAppBridgeService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, JarvisWhatsAppBridgeService::class.java).apply {
                action = ACTION_STOP
            }
            context.stopService(intent)
        }
    }
}
