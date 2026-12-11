package dev.jarvis.screencast

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import java.util.UUID
import java.security.MessageDigest

/**
 * JARVIS is a local Phone-app call provider only.
 *
 * It deliberately does NOT register as CAPABILITY_CONNECTION_MANAGER and
 * never intercepts/proxies carrier SIM calls. The previous SIM-call-manager
 * proxy path could destabilize Telecom on some Android 10 vendor builds.
 * Ordinary calls must remain owned by Android's selected SIM account.
 */
class JarvisConnectionService : ConnectionService() {
    companion object {
        const val EXTRA_MESSAGE = "dev.jarvis.screencast.owner.MESSAGE"
        const val EXTRA_REASON = "dev.jarvis.screencast.owner.REASON"
        private const val ACCOUNT_ID = "jarvis-local-owner"
        private const val PREFS = "jarvis_owner_calls"
        private const val TOKEN_KEY = "audio_token"
        private const val LAST_CALL_FINGERPRINT = "last_call_fingerprint"
        private const val LAST_CALL_AT = "last_call_at"
        private const val CALL_DEDUPE_WINDOW_MS = 600_000L
        private const val JARVIS_NANP = "12025550147"
        private const val JARVIS_LOCAL = "2025550147"

        @Volatile var activeConnection: OwnerConnection? = null

        fun accountHandle(context: Context): PhoneAccountHandle =
            PhoneAccountHandle(ComponentName(context, JarvisConnectionService::class.java), ACCOUNT_ID)

        fun registerAccount(context: Context) {
            val telecom = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            // IMPORTANT: CALL_PROVIDER only. Never claim CONNECTION_MANAGER:
            // this app must not sit in the carrier SIM call path.
            val account = PhoneAccount.builder(accountHandle(context), "J.A.R.V.I.S.")
                .setCapabilities(PhoneAccount.CAPABILITY_CALL_PROVIDER)
                .setSupportedUriSchemes(listOf(PhoneAccount.SCHEME_TEL))
                .setShortDescription("Local JARVIS voice assistant")
                .build()
            telecom.registerPhoneAccount(account)
        }

        fun incomingCall(context: Context, message: String, reason: String): Boolean {
            return try {
                val cleanMessage = message.trim().take(1200)
                val cleanReason = reason.trim().take(100)
                require(cleanMessage.isNotBlank()) { "A call message is required." }
                val identity = "$cleanReason\\n$cleanMessage".toByteArray(Charsets.UTF_8)
                val fingerprint = MessageDigest.getInstance("SHA-256")
                    .digest(identity)
                    .joinToString("") { "%02x".format(it) }
                val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val now = System.currentTimeMillis()
                if (prefs.getString(LAST_CALL_FINGERPRINT, null) == fingerprint &&
                    now - prefs.getLong(LAST_CALL_AT, 0L) < CALL_DEDUPE_WINDOW_MS
                ) {
                    android.util.Log.i("JARVIS-CALL", "Suppressed duplicate owner call request within the dedupe window.")
                    return true
                }
                registerAccount(context)
                val extras = Bundle().apply {
                    putString(EXTRA_MESSAGE, cleanMessage)
                    putString(EXTRA_REASON, cleanReason)
                }
                val telecom = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                telecom.addNewIncomingCall(accountHandle(context), extras)
                prefs.edit()
                    .putString(LAST_CALL_FINGERPRINT, fingerprint)
                    .putLong(LAST_CALL_AT, now)
                    .apply()
                true
            } catch (error: Exception) {
                android.util.Log.e("JARVIS-CALL", "Could not report local incoming call to Telecom", error)
                false
            }
        }

        fun audioToken(context: Context): String {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val existing = prefs.getString(TOKEN_KEY, null)
            if (!existing.isNullOrBlank()) return existing
            val created = UUID.randomUUID().toString().replace("-", "") +
                UUID.randomUUID().toString().replace("-", "")
            prefs.edit().putString(TOKEN_KEY, created).apply()
            return created
        }

        fun startAudio(context: Context, initialMessage: String) {
            OwnerCallAudioService.start(context, initialMessage)
        }

        fun stopAudio(context: Context) {
            OwnerCallAudioService.stop(context)
        }

        fun onAudioReady(expected: OwnerConnection?) {
            if (expected == null || activeConnection !== expected) return
            expected.let { connection ->
                if (connection.state == Connection.STATE_DIALING ||
                    connection.state == Connection.STATE_RINGING) {
                    connection.setActive()
                }
            }
        }

        fun onAudioFailed(expected: OwnerConnection?) {
            // Ignore late errors belonging to a call that has already been replaced.
            if (expected == null || activeConnection !== expected) return
            expected.setDisconnected(DisconnectCause(DisconnectCause.ERROR))
            expected.destroy()
            activeConnection = null
        }
    }

    override fun onCreateIncomingConnection(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest
    ): Connection {
        // This parameter identifies an optional Telecom connection manager; it
        // does NOT identify the destination SIM account. A legitimate managed
        // call can therefore have a non-null value. Never reject a JARVIS call
        // based on it; SIM isolation is enforced by registering only our
        // CALL_PROVIDER account and validating the JARVIS destination below.
        if (connectionManagerPhoneAccount != null) {
            android.util.Log.i("JARVIS-CALL", "Telecom supplied a connection-manager handle for the local JARVIS call.")
        }

        val message = request.extras?.getString(EXTRA_MESSAGE)
            .orEmpty().ifBlank { "JARVIS has an update." }
        return OwnerConnection(this, message, incoming = true).also {
            activeConnection = it
        }
    }

    override fun onCreateOutgoingConnection(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest
    ): Connection {
        // connectionManagerPhoneAccount is not a SIM-routing indicator.
        // The explicit JARVIS PhoneAccountHandle and destination validation
        // below keep this provider isolated from ordinary carrier calls.
        if (connectionManagerPhoneAccount != null) {
            android.util.Log.i("JARVIS-CALL", "Telecom supplied a connection-manager handle for the local JARVIS call.")
        }

        val address = request.address
        val dialString = address?.schemeSpecificPart.orEmpty()
        val normalizedNumber = dialString.filter { it.isDigit() }
        val isJarvisDestination =
            normalizedNumber == JARVIS_NANP || normalizedNumber == JARVIS_LOCAL

        if (!isJarvisDestination || address?.scheme != PhoneAccount.SCHEME_TEL) {
            android.util.Log.w("JARVIS-CALL", "Refusing non-JARVIS destination on the local-only call account.")
            return Connection.createFailedConnection(DisconnectCause(DisconnectCause.ERROR))
        }

        val connection = OwnerConnection(
            this,
            "Hello. Jarvis is ready. How can I help?",
            incoming = false
        )
        activeConnection = connection
        connection.setAddress(
            Uri.fromParts(PhoneAccount.SCHEME_TEL, "+12025550147", null),
            TelecomManager.PRESENTATION_ALLOWED
        )
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (activeConnection === connection && connection.state == Connection.STATE_DIALING) {
                startAudio(this, connection.message)
            }
        }, 300L)
        android.util.Log.i("JARVIS-CALL", "Handling JARVIS destination locally; carrier SIM is not used.")
        return connection
    }

    override fun onCreateOutgoingConnectionFailed(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest
    ) {
        super.onCreateOutgoingConnectionFailed(connectionManagerPhoneAccount, request)
        android.util.Log.w("JARVIS-CALL", "Telecom could not create the local JARVIS outgoing connection.")
    }

    override fun onCreateIncomingConnectionFailed(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest
    ) {
        super.onCreateIncomingConnectionFailed(connectionManagerPhoneAccount, request)
        android.util.Log.w("JARVIS-CALL", "Telecom could not create the local JARVIS incoming connection.")
    }

    class OwnerConnection(
        private val appContext: Context,
        val message: String,
        val incoming: Boolean
    ) : Connection() {
        init {
            setCallerDisplayName("J.A.R.V.I.S.", TelecomManager.PRESENTATION_ALLOWED)
            setAddress(
                Uri.fromParts(PhoneAccount.SCHEME_TEL, "+$JARVIS_NANP", null),
                TelecomManager.PRESENTATION_ALLOWED
            )
            setAudioModeIsVoip(true)
            setConnectionProperties(0)
            if (incoming) setRinging() else setDialing()
        }

        override fun onAnswer() {
            setActive()
            startAudio(appContext, message)
        }

        override fun onAnswer(videoState: Int) {
            setActive()
            startAudio(appContext, message)
        }

        override fun onReject() {
            finish(DisconnectCause.REJECTED)
        }

        override fun onDisconnect() {
            finish(DisconnectCause.LOCAL)
        }

        override fun onAbort() {
            finish(DisconnectCause.CANCELED)
        }

        private fun finish(code: Int) {
            stopAudio(appContext)
            if (state != STATE_DISCONNECTED) {
                setDisconnected(DisconnectCause(code))
                destroy()
            }
            if (activeConnection === this) activeConnection = null
        }
    }
}
