package com.shomer.phone.vvm

import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale

/**
 * Legacy stock VVM3 DIGEST-MD5, usable only inside the already hostname-validated TLS
 * connection. No security-layer negotiation, authzid, fallback or password disclosure.
 * RFC 2831 auth qop with a fresh random client nonce and verified server rspauth.
 */
internal object ImapDigestMd5 {
    private fun fail(): Nothing = throw IOException("Unsupported mailbox authentication challenge")
    private fun directives(raw: String): Map<String, String> {
        if (raw.length !in 1..8192 || raw.any { it.code !in 32..126 }) fail()
        val result = linkedMapOf<String, String>()
        var i = 0
        fun whitespace() { while (i < raw.length && raw[i] == ' ') i++ }
        while (i < raw.length) {
            whitespace()
            val start = i
            while (i < raw.length && (raw[i].isLetterOrDigit() || raw[i] == '-' || raw[i] == '_')) i++
            if (i == start) fail()
            val key = raw.substring(start, i).lowercase(Locale.ROOT)
            whitespace()
            if (i >= raw.length || raw[i++] != '=') fail()
            whitespace()
            val value = if (i < raw.length && raw[i] == '"') {
                i++
                val out = StringBuilder()
                var closed = false
                while (i < raw.length) {
                    val c = raw[i++]
                    if (c == '"') { closed = true; break }
                    if (c == '\\') {
                        if (i >= raw.length) fail()
                        out.append(raw[i++])
                    } else out.append(c)
                }
                if (!closed) fail()
                out.toString()
            } else {
                val at = i
                while (i < raw.length && raw[i] != ',') i++
                raw.substring(at, i).trim()
            }
            if (value.length > 1024 || result.put(key, value) != null) fail()
            whitespace()
            if (i == raw.length) break
            if (raw[i++] != ',' || i == raw.length) fail()
        }
        return result
    }
    private fun md5(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes)
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
    private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    private fun bytes(s: String) = s.toByteArray(Charsets.US_ASCII)

    class Reply private constructor(val encoded: String, private val auth: String) {
        override fun toString() = "Reply(redacted)"
        fun serverVerified(encoded: String): Boolean = runCatching {
            val received = directives(decode(encoded))
            received.keys == setOf("rspauth") && MessageDigest.isEqual(bytes(received.getValue("rspauth").lowercase(Locale.ROOT)), bytes(auth))
        }.getOrDefault(false)
        companion object {
            internal fun of(response: String, auth: String) = Reply(Base64.getEncoder().encodeToString(bytes(response)), auth)
        }
    }
    private fun decode(encoded: String): String {
        if (encoded.length !in 1..12288 || !Regex("[A-Za-z0-9+/=]+").matches(encoded)) fail()
        val raw = runCatching { Base64.getDecoder().decode(encoded) }.getOrElse { fail() }
        if (raw.any { it.toInt() !in 32..126 }) fail()
        return raw.toString(Charsets.US_ASCII)
    }

    fun respond(encoded: String, credentials: VvmMailboxPolicy.Credentials,
                cnonce: String = Base64.getEncoder().encodeToString(ByteArray(24).also(SecureRandom()::nextBytes))): Reply {
        val d = directives(decode(encoded))
        if (d["algorithm"]?.lowercase(Locale.ROOT) != "md5-sess" ||
            d["charset"]?.lowercase(Locale.ROOT)?.let { it != "utf-8" } == true ||
            d["qop"]?.split(',')?.map(String::trim)?.none { it.equals("auth", true) } == true) fail()
        val nonce = d["nonce"]?.takeIf { it.isNotEmpty() } ?: fail()
        val realm = d["realm"].orEmpty()
        val host = VvmMailboxPolicy.approvedHost(credentials.host) ?: fail()
        if (!VvmMailboxPolicy.credentialSafe(credentials.username) || !VvmMailboxPolicy.credentialSafe(credentials.password) ||
            !VvmMailboxPolicy.credentialSafe(cnonce)) fail()
        val uri = "imap/$host"
        val a1 = hex(md5(md5(bytes("${credentials.username}:$realm:${credentials.password}")) + bytes(":$nonce:$cnonce")))
        fun response(method: String): String {
            val a2 = hex(md5(bytes("$method:$uri")))
            return hex(md5(bytes("$a1:$nonce:00000001:$cnonce:auth:$a2")))
        }
        val directives = listOfNotNull(
            "charset=utf-8".takeIf { d["charset"] != null },
            "username=${quote(credentials.username)}", "realm=${quote(realm)}", "nonce=${quote(nonce)}",
            "nc=00000001", "cnonce=${quote(cnonce)}", "digest-uri=${quote(uri)}",
            "response=${response("AUTHENTICATE")}", "qop=auth")
        return Reply.of(directives.joinToString(","), response(""))
    }
}
