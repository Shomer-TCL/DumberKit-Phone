package com.shomer.phone.vvm

import java.io.InputStream
import java.io.OutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Locale
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Minimal read-only IMAP client. No general raw command entry point, STARTTLS before LOGIN,
 * exact UID on fetch, bounded literals/line count/deadline. A server that needs proprietary
 * auth or unsupported IMAP extensions fails closed.
 */
internal class BoundedImap private constructor(
    private var socket: Socket,
    private val deadlineNanos: Long,
    private val stillAllowed: () -> Boolean,
    private val diagnostic: (Signal) -> Unit
) : Closeable {
    private var input: InputStream = socket.getInputStream().buffered()
    private var output: OutputStream = socket.getOutputStream().buffered()
    private var seq = 0
    private var mailboxValidity = 0L
    private var encrypted = false
    private var writable = false
    private var uidPlus = false

    enum class Signal {
        GREETING_ATTEMPTED, GREETING_OK, GREETING_FAILED,
        CAPABILITY_ATTEMPTED, CAPABILITY_OK, CAPABILITY_FAILED,
        STARTTLS_ATTEMPTED, STARTTLS_OK, STARTTLS_FAILED, READ_TIMEOUT,
        IMAP_RESPONSE_NO, IMAP_RESPONSE_BAD, IMAP_RESPONSE_BYE, IMAP_RESPONSE_EOF,
        IMAP_RESPONSE_INVALID, IMAP_RESPONSE_WRONG_TAG, IMAP_CAPABILITY_EMPTY, IMAP_IO_ERROR,
        TLS_ATTEMPTED, TLS_OK, TLS_REJECTED, AUTH_ATTEMPTED, AUTH_DIGEST_MD5, AUTH_LOGIN, AUTH_OK, AUTH_REJECTED, OPEN_OK, IMAP_FAILED
    }
    data class Message(val key: VvmMailboxPolicy.MessageKey, val seen: Boolean, val raw: ByteArray)
    private data class Response(val line: String, val literal: ByteArray? = null) {
        override fun toString() = "Response(redacted)"
    }

    private fun checkBudget() {
        if (!stillAllowed() || System.nanoTime() > deadlineNanos) throw IOException("Mailbox operation expired")
    }

    private fun protocolFailure(signal: Signal): Nothing {
        diagnostic(signal)
        throw IOException("Invalid or rejected IMAP response")
    }

    private fun line(): String {
        checkBudget()
        setReadDeadline()
        val out = ByteArrayOutputStream()
        while (out.size() < 16384) {
            checkBudget()
            val b = input.read()
            if (b < 0) protocolFailure(Signal.IMAP_RESPONSE_EOF)
            if (b == 13) {
                if (input.read() != 10) protocolFailure(Signal.IMAP_RESPONSE_INVALID)
                checkBudget()
                return out.toString(Charsets.US_ASCII.name())
            }
            if (b == 10 || b == 0) protocolFailure(Signal.IMAP_RESPONSE_INVALID)
            out.write(b)
        }
        protocolFailure(Signal.IMAP_RESPONSE_INVALID)
    }

    private fun setReadDeadline() {
        val remainingMs = ((deadlineNanos - System.nanoTime()) / 1_000_000).coerceAtLeast(1)
        socket.soTimeout = minOf(remainingMs, READ_TIMEOUT_MS.toLong()).toInt()
    }

    private fun literal(length: Int, max: Int): ByteArray {
        if (length !in 0..max) throw IOException("Oversized IMAP literal")
        val bytes = ByteArray(length)
        var position = 0
        while (position < bytes.size) {
            checkBudget()
            setReadDeadline()
            val n = input.read(bytes, position, bytes.size - position)
            if (n <= 0) throw IOException("Incomplete IMAP literal")
            position += n
        }
        return bytes
    }

    private fun command(command: String, maxLiteral: Int = 0): List<Response> {
        checkBudget()
        // Exact TCL stock ImapConnection.sendCommand uses decimal Integer.toString tags.
        val tag = (++seq).toString()
        output.write("$tag $command\r\n".toByteArray(Charsets.US_ASCII))
        output.flush()
        val out = ArrayList<Response>()
        while (out.size < 2048) {
            val line = line()
            if (line.startsWith("$tag ")) {
                when (line.substringAfter(' ').substringBefore(' ').uppercase(Locale.ROOT)) {
                    "OK" -> Unit
                    "NO" -> protocolFailure(Signal.IMAP_RESPONSE_NO)
                    "BAD" -> protocolFailure(Signal.IMAP_RESPONSE_BAD)
                    else -> protocolFailure(Signal.IMAP_RESPONSE_INVALID)
                }
                out.add(Response(line))
                return out
            }
            if (line.startsWith("* BYE", ignoreCase = true))
                protocolFailure(Signal.IMAP_RESPONSE_BYE)
            if (line.startsWith("+")) protocolFailure(Signal.IMAP_RESPONSE_INVALID)
            // A bare non-untagged response may be a trailing literal parenthesis.
            // Inside the literal path it is consumed separately; here reject mismatched tagged replies.
            if (!line.startsWith("* ")) protocolFailure(Signal.IMAP_RESPONSE_WRONG_TAG)
            val count = Regex("\\{([0-9]+)\\}$").find(line)?.groupValues?.get(1)
            if (count != null) {
                if (maxLiteral == 0 || out.any { it.literal != null }) throw IOException("Unexpected IMAP literal")
                val data = literal(count.toIntOrNull() ?: throw IOException("Invalid IMAP literal"), maxLiteral)
                // FETCH attributes are unordered on the wire (RFC 3501). Servers may return
                // UID/FLAGS after the literal; never infer identity from the requested UID.
                val tail = line()
                // Fetch fields may follow the literal in any order, including BODYSTRUCTURE
                // and INTERNALDATE. Parse the combined bounded attribute list, not quoted text.
                ImapFetchFields.parse(line + " " + tail)
                out.add(Response(line + " " + tail, data))
            } else out.add(Response(line))
        }
        throw IOException("Too many IMAP responses")
    }

    private fun capabilities(): Set<String> {
        diagnostic(Signal.CAPABILITY_ATTEMPTED)
        try {
            val capabilities = command("CAPABILITY")
                .mapNotNull { row ->
                    val value = row.line
                    if (value.startsWith("* CAPABILITY ", true)) value.substring(13)
                    else Regex("""^(?:\*|[0-9]+) OK \[CAPABILITY ([^\]]+)\]""", RegexOption.IGNORE_CASE)
                        .find(value)?.groupValues?.get(1)
                }
                .flatMap { it.uppercase(Locale.ROOT).split(' ').filter(String::isNotBlank) }.toSet()
            if (capabilities.isEmpty()) protocolFailure(Signal.IMAP_CAPABILITY_EMPTY)
            diagnostic(Signal.CAPABILITY_OK)
            return capabilities
        } catch (e: Throwable) { diagnostic(Signal.CAPABILITY_FAILED); throw e }
    }

    private fun tls(host: String, port: Int) {
        diagnostic(Signal.TLS_ATTEMPTED)
        try {
        checkBudget()
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val secured = factory.createSocket(socket, host, port, true) as SSLSocket
        socket = secured
        setReadDeadline()
        secured.sslParameters = secured.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        secured.enabledProtocols = secured.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
        secured.startHandshake()
        checkBudget()
        encrypted = true
        input = secured.inputStream.buffered()
        output = secured.outputStream.buffered()
        diagnostic(Signal.TLS_OK)
        } catch (e: Throwable) {
            diagnostic(Signal.TLS_REJECTED)
            throw e
        }
    }

    private fun greeting() {
        diagnostic(Signal.GREETING_ATTEMPTED)
        try {
            val greeting = line()
            if (!(greeting.equals("* OK", true) || greeting.startsWith("* OK ", true)))
                throw IOException("Mailbox unavailable")
            diagnostic(Signal.GREETING_OK)
        } catch (e: Throwable) { diagnostic(Signal.GREETING_FAILED); throw e }
    }

    private fun quote(value: String): String {
        require(VvmMailboxPolicy.credentialSafe(value))
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }

    /** SASL challenge/response only after verified TLS. Exact tagged completion, no fallback. */
    private fun digestLogin(credentials: VvmMailboxPolicy.Credentials) {
        check(encrypted)
        val tag = (++seq).toString()
        fun send(wire: String) {
            checkBudget()
            output.write((wire + "\r\n").toByteArray(Charsets.US_ASCII))
            output.flush()
        }
        fun response(): String {
            for (ignored in 0 until 16) {
                val row = line()
                if (row.startsWith("* BYE", true)) protocolFailure(Signal.IMAP_RESPONSE_BYE)
                if (row.startsWith("* ")) continue
                if (row.startsWith("$tag NO ", true)) protocolFailure(Signal.IMAP_RESPONSE_NO)
                if (row.startsWith("$tag BAD ", true)) protocolFailure(Signal.IMAP_RESPONSE_BAD)
                return row
            }
            protocolFailure(Signal.IMAP_RESPONSE_INVALID)
        }
        fun challenge(): String {
            val row = response()
            if (!row.startsWith("+ ") || row.length <= 2) protocolFailure(Signal.IMAP_RESPONSE_INVALID)
            return row.substring(2)
        }
        send("$tag AUTHENTICATE DIGEST-MD5")
        val reply = ImapDigestMd5.respond(challenge(), credentials)
        send(reply.encoded)
        if (!reply.serverVerified(challenge())) throw IOException("Mailbox authentication verification failed")
        send("")
        val row = response()
        if (!(row.equals("$tag OK", true) || row.startsWith("$tag OK ", true)))
            protocolFailure(Signal.IMAP_RESPONSE_INVALID)
    }

    private fun open(credentials: VvmMailboxPolicy.Credentials, writeMode: Boolean) {
        val host = VvmMailboxPolicy.approvedHost(credentials.host) ?: throw IOException("Untrusted carrier hostname")
        require(credentials.port == 143 || credentials.port == 993)
        if (credentials.port == 993) {
            tls(host, credentials.port)
            greeting()
        } else {
            greeting()
            if ("STARTTLS" !in capabilities()) {
                diagnostic(Signal.STARTTLS_FAILED)
                diagnostic(Signal.TLS_REJECTED)
                throw IOException("Carrier TLS required")
            }
            diagnostic(Signal.STARTTLS_ATTEMPTED)
            try {
                command("STARTTLS")
                diagnostic(Signal.STARTTLS_OK)
            } catch (e: Throwable) { diagnostic(Signal.STARTTLS_FAILED); throw e }
            tls(host, credentials.port)
        }
        val caps = capabilities()
        if (!encrypted || ("LOGINDISABLED" in caps && "AUTH=DIGEST-MD5" !in caps)) {
            diagnostic(Signal.AUTH_REJECTED); throw IOException("Secure login unavailable")
        }
        diagnostic(Signal.AUTH_ATTEMPTED)
        try {
            if ("AUTH=DIGEST-MD5" in caps) {
                diagnostic(Signal.AUTH_DIGEST_MD5)
                digestLogin(credentials)
            } else {
                diagnostic(Signal.AUTH_LOGIN)
                command("LOGIN ${quote(credentials.username)} ${quote(credentials.password)}")
            }
            diagnostic(Signal.AUTH_OK)
        } catch (e: Throwable) { diagnostic(Signal.AUTH_REJECTED); throw e }
        val mailbox = command(if (writeMode) "SELECT INBOX" else "EXAMINE INBOX")
        writable = writeMode && mailbox.any { it.line.contains("[READ-WRITE]", true) } &&
            mailbox.none { it.line.contains("[READ-ONLY]", true) }
        if (writable) uidPlus = "UIDPLUS" in capabilities()
        val validity = mailbox.mapNotNull {
            Regex("\\[UIDVALIDITY ([0-9]+)\\]", RegexOption.IGNORE_CASE).find(it.line)?.groupValues?.get(1)?.toLongOrNull()
        }.distinct()
        if (validity.size != 1 || validity[0] !in 1..4_294_967_295L) throw IOException("Missing mailbox identity")
        mailboxValidity = validity[0]
        diagnostic(Signal.OPEN_OK)
    }

    fun keys(): List<VvmMailboxPolicy.MessageKey> {
        if (mailboxValidity == 0L) throw IOException("Mailbox not open")
        val searches = command("UID SEARCH 1:* NOT DELETED").filter { it.line.startsWith("* SEARCH", true) }
        if (searches.size != 1) throw IOException("Invalid IMAP search")
        val ids = searches.single().line.substring(8).trim().split(Regex(" +")).filter(String::isNotBlank)
        if (ids.size > VvmMailboxPolicy.MAX_MESSAGES || ids.distinct().size != ids.size)
            throw IOException("Mailbox size unsupported")
        return ids.map {
            VvmMailboxPolicy.MessageKey(mailboxValidity, it.toLongOrNull() ?: throw IOException("Invalid message UID"))
        }
    }

    fun metadata(key: VvmMailboxPolicy.MessageKey): MailboxMime.Metadata? {
        val row = fetchResponse(key, "UID FLAGS INTERNALDATE RFC822.SIZE BODY.PEEK[HEADER.FIELDS (date subject from content-type to cc message-id content-duration)] BODYSTRUCTURE")
        val structure = row.second["BODYSTRUCTURE"] ?: throw IOException("Missing message structure")
        if (!Regex("\\(\\s*(?:\"AUDIO\"|AUDIO)\\s+(?:\"[A-Z0-9-]+\"|[A-Z0-9-]+)(?=\\s|\\))", RegexOption.IGNORE_CASE).containsMatchIn(structure)) return null
        val raw = row.first.literal ?: throw IOException("Missing message header")
        return MailboxMime.metadata(raw, key, "\\SEEN" in ImapFetchFields.flags(row.second), row.second["INTERNALDATE"])
    }

    private fun fetchResponse(key: VvmMailboxPolicy.MessageKey, requested: String): Pair<Response, Map<String, String>> {
        if (key.validity != mailboxValidity) throw IOException("Mailbox identity changed")
        val isHeader = "HEADER.FIELDS" in requested
        val rows = command("UID FETCH ${key.uid} ($requested)",
            if (isHeader) 32768 else VvmMailboxPolicy.MAX_RAW_MESSAGE)
        val fetched = rows.singleOrNull { it.literal != null && it.line.startsWith("* ") && " FETCH " in it.line.uppercase(Locale.ROOT) }
            ?: throw IOException("Message unavailable")
        val fields = ImapFetchFields.parse(fetched.line)
        if (fields["UID"]?.toLongOrNull() != key.uid) throw IOException("Wrong message UID")
        if ("\\DELETED" in ImapFetchFields.flags(fields)) throw IOException("Message deleted")
        val bodyKey = if (isHeader) "BODY[HEADER.FIELDS (DATE SUBJECT FROM CONTENT-TYPE TO CC MESSAGE-ID CONTENT-DURATION)]" else "BODY[]"
        // Header field order may differ; compare the requested field set rather than literal ordering.
        fields.entries.singleOrNull { (name, value) ->
            value == "{${fetched.literal!!.size}}" && (name == bodyKey || (isHeader &&
                name.startsWith("BODY[HEADER.FIELDS (") && name.endsWith(")]") &&
                name.substringAfter('(').substringBeforeLast(')').split(' ').filter(String::isNotBlank).toSet() ==
                    bodyKey.substringAfter('(').substringBeforeLast(')').split(' ').toSet()))
        } ?: throw IOException("Unexpected message body")
        return fetched to fields
    }

    fun fetch(key: VvmMailboxPolicy.MessageKey): Message {
        val row = fetchResponse(key, "UID FLAGS BODY.PEEK[]")
        return Message(key, "\\SEEN" in ImapFetchFields.flags(row.second), row.first.literal!!)
    }

    private fun flags(key: VvmMailboxPolicy.MessageKey): Set<String>? {
        if (key.validity != mailboxValidity) throw IOException("Mailbox identity changed")
        val rows = command("UID FETCH ${key.uid} (UID FLAGS)").filter {
            it.line.startsWith("* ") && " FETCH " in it.line.uppercase(Locale.ROOT)
        }
        if (rows.isEmpty()) return null
        val fields = ImapFetchFields.parse(rows.singleOrNull()?.line ?: throw IOException("Ambiguous UID response"))
        if (fields["UID"]?.toLongOrNull() != key.uid) throw IOException("Wrong message UID")
        return ImapFetchFields.flags(fields)
    }

    /** Only called after persisting an explicitly selected user operation. */
    fun markSeen(key: VvmMailboxPolicy.MessageKey): Boolean {
        if (!writable || key.validity != mailboxValidity) return false
        val old = flags(key) ?: return false
        if ("\\DELETED" in old) return false
        if ("\\SEEN" !in old) command("UID STORE ${key.uid} +FLAGS.SILENT (\\Seen)")
        return flags(key)?.contains("\\SEEN") == true
    }

    /** UIDPLUS is mandatory; never use mailbox-wide EXPUNGE or the CLOSE command. */
    fun removeSelected(key: VvmMailboxPolicy.MessageKey): Boolean {
        if (!writable || !uidPlus || key.validity != mailboxValidity) return false
        val old = flags(key) ?: return true // same authenticated mailbox generation, exact UID absent
        if ("\\DELETED" !in old) command("UID STORE ${key.uid} +FLAGS.SILENT (\\Deleted)")
        if (flags(key)?.contains("\\DELETED") != true) return false
        command("UID EXPUNGE ${key.uid}")
        return flags(key) == null
    }

    override fun close() { runCatching { socket.close() } }

    companion object {
        // Socket is already connected using the selected Android cellular network. Never use a
        // fallback/default network. Certificate validation is independently done by default TLS.
        internal const val READ_TIMEOUT_MS = 60_000
        private const val OPERATION_TIMEOUT_NS = 90_000_000_000L
        fun connect(socket: Socket, credentials: VvmMailboxPolicy.Credentials, writeMode: Boolean = false, diagnostic: (Signal) -> Unit = {}, stillAllowed: () -> Boolean): BoundedImap {
            socket.soTimeout = READ_TIMEOUT_MS
            val client = BoundedImap(socket, System.nanoTime() + OPERATION_TIMEOUT_NS, stillAllowed, diagnostic)
            try { client.open(credentials, writeMode); return client } catch (error: Throwable) {
                client.close()
                if (error is SocketTimeoutException) diagnostic(Signal.READ_TIMEOUT)
                else if (error is java.net.SocketException) diagnostic(Signal.IMAP_IO_ERROR)
                diagnostic(Signal.IMAP_FAILED)
                // Do not expose network exceptions or server content to logs or UI.
                throw IOException("Secure mailbox could not be opened")
            }
        }
    }
}
