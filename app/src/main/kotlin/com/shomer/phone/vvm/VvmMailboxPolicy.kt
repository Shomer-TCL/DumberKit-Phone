package com.shomer.phone.vvm

import java.util.Locale

/**
 * Restrict the first mailbox client to source-confirmed VVM3 profiles. STATUS SMS is NOT
 * authenticated: no status message can authorize a host outside a verified carrier domain.
 * This policy does not authorize acquisition by itself; an explicit per-SIM attempt, host
 * review, carrier-network selection and TLS hostname validation are separate requirements.
 */
internal object VvmMailboxPolicy {
    const val MAX_MESSAGES = 500
    const val MAX_RAW_MESSAGE = 8 * 1024 * 1024
    const val MAX_AUDIO = 5 * 1024 * 1024
    const val STATUS_WINDOW_MS = 120_000L
    private val hostLabel = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
    // Verizon official VVM endpoints use imsvm.com and vzims.com; OneTalk documentation only
    // establishes carrier control of these domains, not compatibility with consumer accounts.
    private val verifiedDomains = setOf("imsvm.com", "vzims.com")

    fun approvedHost(host: String): String? {
        val canonical = host.lowercase(Locale.ROOT)
        if (canonical.length !in 5..253 || canonical.any { it.code > 127 }) return null
        if (!canonical.split('.').all { hostLabel.matches(it) }) return null
        if (verifiedDomains.none { canonical.endsWith(".$it") }) return null
        return canonical
    }

    data class Credentials(val host: String, val port: Int, val username: String, val password: String) {
        override fun toString() = "Credentials(redacted)"
    }

    fun status(fields: Map<String, String?>): Credentials? {
        // Existing, initialized mailbox only. No automatic subscription or activation.
        if (fields["st"] != "R" || fields["rc"] != "0") return null
        val host = approvedHost(fields["srv"] ?: return null) ?: return null
        val port = fields["ipt"]?.toIntOrNull()?.takeIf { it == 143 || it == 993 } ?: return null
        val username = fields["u"]?.takeIf(::credentialSafe) ?: return null
        val password = fields["pw"]?.takeIf(::credentialSafe) ?: return null
        return Credentials(host, port, username, password)
    }

    /** Stock VVM3 derives the subscriber number from the username before @.
     * Match the complete NANP identity, not a four-digit suffix; fail closed if unavailable. */
    enum class LineMatch { MATCH, UNAVAILABLE, CONFLICT, MISMATCH }

    fun subscriberMatches(username: String, frameworkNumbers: List<String>): Boolean =
        lineMatch(username, frameworkNumbers) == LineMatch.MATCH

    fun lineMatch(username: String, frameworkNumbers: List<String>): LineMatch {
        fun normalize(raw: String): String? {
            if (!Regex("[+0-9 ()-]+").matches(raw)) return null
            val digits = raw.filter { it in '0'..'9' }.let { if (it.length == 11 && it[0] == '1') it.drop(1) else it }
            return digits.takeIf { it.length == 10 }
        }
        if (username.count { it == '@' } != 1) return LineMatch.MISMATCH
        val userNumber = normalize(username.substringBefore('@')) ?: return LineMatch.MISMATCH
        val numbers = frameworkNumbers.mapNotNull(::normalize).distinct()
        return when {
            numbers.isEmpty() -> LineMatch.UNAVAILABLE
            numbers.size > 1 -> LineMatch.CONFLICT
            numbers.single() != userNumber -> LineMatch.MISMATCH
            else -> LineMatch.MATCH
        }
    }

    fun credentialSafe(s: String) = s.length in 1..256 && s.all { it.code in 32..126 }

    fun eligible(identity: String, pendingIdentity: String, elapsed: Long, pendingAt: Long): Boolean =
        identity.isNotBlank() && identity == pendingIdentity && pendingAt >= 0 &&
            elapsed >= pendingAt && elapsed - pendingAt <= STATUS_WINDOW_MS

    fun sourceScope(source: String?): String? = if (MessageKey.parse(source) == null) null else source!!.split(':')[1]

    data class MessageKey(val validity: Long, val uid: Long) {
        init { require(validity in 1..4_294_967_295L && uid in 1..4_294_967_295L) }
        fun sourceData(scope: String): String {
            require(Regex("[a-f0-9]{32}").matches(scope))
            return "shomer-vvm3:$scope:$validity:$uid"
        }
        companion object {
            fun parse(source: String?): MessageKey? {
                val parts = source?.split(':') ?: return null
                if (parts.size != 4 || parts[0] != "shomer-vvm3" || !Regex("[a-f0-9]{32}").matches(parts[1])) return null
                val validity = parts[2].toLongOrNull() ?: return null
                val uid = parts[3].toLongOrNull() ?: return null
                return runCatching { MessageKey(validity, uid) }.getOrNull()
            }
        }
    }
}
