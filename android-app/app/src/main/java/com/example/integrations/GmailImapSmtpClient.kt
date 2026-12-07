package com.example.integrations

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

data class GmailSummaryMessage(
    val seqId: String,
    val from: String,
    val subject: String,
    val date: String,
    val snippet: String
)

/**
 * Pure-Kotlin TLS IMAP (imap.gmail.com:993) and SMTP (smtp.gmail.com:465) client for Gmail
 * using a user's Gmail address + 16-character Google App Password — zero Termux, zero extra jars.
 *
 * Security guarantees:
 *  - Strictly host-pinned to `imap.gmail.com` and `smtp.gmail.com` over TLS with hostname verification
 *  - Strips CR/LF control characters from all command/header fields to prevent protocol injection
 *  - Never logs passwords or auth tokens
 */
class GmailImapSmtpClient {

    suspend fun listMessages(
        email: String,
        appPassword: String,
        query: String = "",
        limit: Int = 6
    ): Result<List<GmailSummaryMessage>> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanEmail = sanitizeSingleLine(email)
            val cleanPass = normalizeAppPassword(appPassword)
            require(cleanEmail.contains("@")) { "Enter a valid Gmail address (e.g. you@gmail.com)." }
            require(cleanPass.length >= 8) { "Enter your 16-character Google App Password." }

            openPinnedTlsSocket(IMAP_HOST, IMAP_PORT).use { socket ->
                val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
                val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, Charsets.UTF_8))

                // Read server greeting (* OK ...)
                val greeting = reader.readLine() ?: error("Gmail IMAP server closed connection.")
                if (!greeting.startsWith("* OK", ignoreCase = true)) {
                    error("Unexpected Gmail IMAP greeting.")
                }

                // 1. LOGIN
                val loginResp = sendImapCommand(
                    writer,
                    reader,
                    "A01",
                    "LOGIN ${imapQuote(cleanEmail)} ${imapQuote(cleanPass)}"
                )
                if (!loginResp.ok) {
                    error("Gmail login failed. Check your Gmail address and 16-char Google App Password (IMAP must be enabled in Gmail settings).")
                }

                // 2. SELECT INBOX (read-only EXAMINE so we never accidentally mark emails read)
                val selectResp = sendImapCommand(writer, reader, "A02", "EXAMINE INBOX")
                if (!selectResp.ok) {
                    error("Could not open Gmail INBOX.")
                }

                // 3. SEARCH (all, unread, or text filter)
                val cleanQuery = sanitizeSingleLine(query).trim()
                val searchCmd = when {
                    cleanQuery.equals("unread", ignoreCase = true) ||
                        cleanQuery.equals("is:unread", ignoreCase = true) -> "SEARCH UNSEEN"
                    cleanQuery.isNotBlank() -> "SEARCH TEXT ${imapQuote(cleanQuery)}"
                    else -> "SEARCH ALL"
                }
                val searchResp = sendImapCommand(writer, reader, "A03", searchCmd)
                val ids = parseImapSearchIds(searchResp.lines)
                    .takeLast(limit.coerceIn(1, 15))
                    .reversed()

                val results = mutableListOf<GmailSummaryMessage>()
                ids.forEachIndexed { idx, seqId ->
                    val tag = "F${10 + idx}"
                    val fetchResp = sendImapCommand(
                        writer,
                        reader,
                        tag,
                        "FETCH $seqId (BODY.PEEK[HEADER.FIELDS (FROM SUBJECT DATE)] BODY.PEEK[TEXT]<0.240>)"
                    )
                    if (fetchResp.ok) {
                        results.add(parseFetchedMessage(seqId, fetchResp.lines))
                    }
                }

                runCatching { sendImapCommand(writer, reader, "A99", "LOGOUT") }
                results
            }
        }
    }

    suspend fun sendEmail(
        email: String,
        appPassword: String,
        to: String,
        subject: String,
        bodyText: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanFrom = sanitizeSingleLine(email)
            val cleanPass = normalizeAppPassword(appPassword)
            val cleanTo = sanitizeSingleLine(to)
            val cleanSubject = sanitizeSingleLine(subject).ifBlank { "(No subject)" }

            require(cleanFrom.contains("@")) { "Enter your Gmail address first in Automate → Connectors." }
            require(cleanPass.length >= 8) { "Enter your Google App Password first in Automate → Connectors." }
            require(cleanTo.contains("@") && !cleanTo.contains("<") && !cleanTo.contains(">")) {
                "Valid recipient email address is required."
            }

            openPinnedTlsSocket(SMTP_HOST, SMTP_PORT).use { socket ->
                val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
                val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, Charsets.UTF_8))

                expectSmtpCode(readSmtpResponse(reader), 220, "Gmail SMTP greeting")
                expectSmtpCode(sendSmtp(writer, reader, "EHLO jarvis.android"), 250, "EHLO")

                val authPayload = Base64.encodeToString(
                    "\u0000$cleanFrom\u0000$cleanPass".toByteArray(Charsets.UTF_8),
                    Base64.NO_WRAP
                )
                val authResp = sendSmtp(writer, reader, "AUTH PLAIN $authPayload")
                if (authResp.code != 235) {
                    error("Gmail SMTP authentication failed (code ${authResp.code}). Verify your Gmail address and 16-char Google App Password.")
                }

                expectSmtpCode(sendSmtp(writer, reader, "MAIL FROM:<$cleanFrom>"), 250, "MAIL FROM")
                expectSmtpCode(sendSmtp(writer, reader, "RCPT TO:<$cleanTo>"), 250, "RCPT TO")
                expectSmtpCode(sendSmtp(writer, reader, "DATA"), 354, "DATA")

                // Dot-stuff body lines per RFC 5321
                val safeBody = bodyText
                    .replace("\r\n", "\n")
                    .replace("\r", "\n")
                    .split("\n")
                    .joinToString("\r\n") { line -> if (line.startsWith(".")) ".$line" else line }

                val rfc2822 = buildString {
                    append("From: $cleanFrom\r\n")
                    append("To: $cleanTo\r\n")
                    append("Subject: $cleanSubject\r\n")
                    append("MIME-Version: 1.0\r\n")
                    append("Content-Type: text/plain; charset=UTF-8\r\n")
                    append("\r\n")
                    append(safeBody)
                    append("\r\n.\r\n")
                }
                writer.write(rfc2822)
                writer.flush()
                expectSmtpCode(readSmtpResponse(reader), 250, "Message send")
                runCatching { sendSmtp(writer, reader, "QUIT") }
                Unit
            }
        }
    }

    private fun openPinnedTlsSocket(host: String, port: Int): SSLSocket {
        require(host == IMAP_HOST || host == SMTP_HOST) { "Unapproved mail host." }
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val socket = factory.createSocket() as SSLSocket
        socket.soTimeout = TIMEOUT_MS
        socket.connect(InetSocketAddress(host, port), TIMEOUT_MS)
        socket.startHandshake()
        val verified = HttpsURLConnection.getDefaultHostnameVerifier().verify(host, socket.session)
        if (!verified) {
            socket.close()
            error("TLS certificate hostname verification failed for $host.")
        }
        return socket
    }

    private data class ImapResponse(val ok: Boolean, val lines: List<String>)

    private fun sendImapCommand(
        writer: BufferedWriter,
        reader: BufferedReader,
        tag: String,
        command: String
    ): ImapResponse {
        writer.write("$tag $command\r\n")
        writer.flush()
        val lines = mutableListOf<String>()
        var ok = false
        while (true) {
            val line = reader.readLine() ?: break
            lines.add(line)
            if (line.startsWith("$tag ", ignoreCase = true)) {
                ok = line.startsWith("$tag OK", ignoreCase = true)
                break
            }
            if (lines.size > 400) break
        }
        return ImapResponse(ok, lines)
    }

    private fun parseImapSearchIds(lines: List<String>): List<String> {
        val searchLine = lines.firstOrNull { it.startsWith("* SEARCH", ignoreCase = true) } ?: return emptyList()
        return searchLine
            .substringAfter("SEARCH", "")
            .trim()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() && it.all(Char::isDigit) }
    }

    private fun parseFetchedMessage(seqId: String, lines: List<String>): GmailSummaryMessage {
        var from = ""
        var subject = ""
        var date = ""
        val snippetParts = mutableListOf<String>()
        var inBodyText = false

        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed == ")" || trimmed.startsWith("F")) continue
            if (trimmed.contains("BODY[TEXT]", ignoreCase = true)) {
                inBodyText = true
                continue
            }
            if (!inBodyText) {
                when {
                    trimmed.startsWith("From:", ignoreCase = true) ->
                        from = decodeHeaderWords(trimmed.substringAfter(":").trim())
                    trimmed.startsWith("Subject:", ignoreCase = true) ->
                        subject = decodeHeaderWords(trimmed.substringAfter(":").trim())
                    trimmed.startsWith("Date:", ignoreCase = true) ->
                        date = trimmed.substringAfter(":").trim().take(22)
                }
            } else {
                if (!trimmed.startsWith("--") && !trimmed.startsWith("Content-", ignoreCase = true)) {
                    val clean = trimmed.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
                    if (clean.isNotEmpty()) snippetParts.add(clean)
                }
            }
        }

        return GmailSummaryMessage(
            seqId = seqId,
            from = from.ifBlank { "Unknown sender" },
            subject = subject.ifBlank { "(No subject)" },
            date = date,
            snippet = snippetParts.joinToString(" ").take(110)
        )
    }

    private fun decodeHeaderWords(raw: String): String {
        val regex = Regex("""=\?([^?]+)\?([BQ])\?([^?]+)\?=""", RegexOption.IGNORE_CASE)
        return regex.replace(raw) { m ->
            val enc = m.groupValues[2].uppercase()
            val payload = m.groupValues[3]
            runCatching {
                if (enc == "B") {
                    String(Base64.decode(payload, Base64.DEFAULT), Charsets.UTF_8)
                } else {
                    payload.replace("_", " ")
                }
            }.getOrDefault(m.value)
        }
    }

    private data class SmtpResponse(val code: Int, val message: String)

    private fun sendSmtp(writer: BufferedWriter, reader: BufferedReader, command: String): SmtpResponse {
        writer.write("$command\r\n")
        writer.flush()
        return readSmtpResponse(reader)
    }

    private fun readSmtpResponse(reader: BufferedReader): SmtpResponse {
        var code = -1
        val sb = StringBuilder()
        while (true) {
            val line = reader.readLine() ?: break
            if (line.length >= 3 && line.substring(0, 3).all(Char::isDigit)) {
                code = line.substring(0, 3).toInt()
            }
            if (sb.isNotEmpty()) sb.append(" ")
            sb.append(line)
            // Multi-line SMTP responses have '-' at index 3; final line has ' ' or end-of-line
            if (line.length < 4 || line[3] == ' ') break
        }
        return SmtpResponse(code, sb.toString())
    }

    private fun expectSmtpCode(resp: SmtpResponse, expected: Int, step: String) {
        if (resp.code != expected) {
            error("Gmail SMTP $step failed (HTTP/SMTP code ${resp.code}).")
        }
    }

    private fun imapQuote(value: String): String {
        val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"")
        return "\"$escaped\""
    }

    private fun sanitizeSingleLine(raw: String): String =
        raw.replace("\r", "").replace("\n", "").trim()

    companion object {
        const val IMAP_HOST = "imap.gmail.com"
        const val IMAP_PORT = 993
        const val SMTP_HOST = "smtp.gmail.com"
        const val SMTP_PORT = 465
        private const val TIMEOUT_MS = 18_000

        fun normalizeAppPassword(raw: String): String =
            raw.replace("\r", "").replace("\n", "").replace(" ", "").trim()
    }
}
