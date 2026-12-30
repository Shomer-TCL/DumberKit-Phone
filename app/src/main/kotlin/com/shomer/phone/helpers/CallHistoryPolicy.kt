package com.shomer.phone.helpers

import com.shomer.phone.models.HistoryIdentity
import com.shomer.phone.models.RecentCall

internal object CallHistoryPolicy {
    const val PRESENTATION_ALLOWED = 1

    fun visibleNumber(raw: String?, presentation: Int): String? =
        raw?.trim()?.takeIf { presentation == PRESENTATION_ALLOWED && it.isNotEmpty() &&
            it != "-1" && it != "-2" && it != "-3" && it.any(Char::isDigit) }

    fun digitsForSearch(text: String): String? {
        if (text.any { !it.isDigit() && !it.isWhitespace() && it !in "+-()." }) return null
        return buildString {
            for (c in text) {
                val digit = Character.digit(c, 10)
                if (digit >= 0) append('0' + digit)
            }
        }.takeIf { it.isNotEmpty() }
    }

    /** An exact key is for data identity, not fuzzy search. Keep extensions/service codes distinct. */
    fun exactNumber(raw: String, e164: (String) -> String?): String? {
        val value = raw.trim().removePrefix("tel:")
        val digits = digitsForSearch(value)
        if (digits == null) return if (value.any(Char::isDigit)) "literal:$value" else null
        return e164(value)?.let { "e164:$it" } ?: ("digits:" + if (value.startsWith('+')) "+$digits" else digits)
    }

    /** Countries that share the +1 numbering plan. */
    private val PLUS_ONE = setOf("US", "CA", "PR", "AG", "AI", "AS", "BB", "BM", "BS", "DM", "DO", "GD", "GU", "JM", "KN",
        "KY", "LC", "MP", "MS", "SX", "TC", "TT", "VC", "VG", "VI")

    /**
     * The key that puts a contact's name on a call: [exactNumber], except that a North American number is the same
     * with +1, with 1 and with neither, also when the phone has no SIM or network to tell its country.
     * [homeCountry] is the SIM's or network's country, blank when unknown.
     */
    fun nameKey(raw: String, homeCountry: String, exact: (String) -> String?): String? {
        val value = raw.trim().removePrefix("tel:")
        val digits = digitsForSearch(value)
        if (digits != null && (homeCountry.isBlank() || homeCountry.uppercase(java.util.Locale.ROOT) in PLUS_ONE)) {
            val national = when {
                digits.length == 11 && digits[0] == '1' -> digits.drop(1)
                digits.length == 10 && !value.startsWith('+') -> digits
                else -> null
            }
            if (national != null && national[0] >= '2' && national[3] >= '2') return "e164:+1$national"
        }
        return exact(raw)
    }

    /** No retained label authority survives a source, permission or private-provider
     * mismatch. A current public/companion projection still needs fresh visibility. */
    fun <Rows, Status> canUseHistoryLabels(current: Boolean,
        indexedRows: Rows, indexedStatus: Status, freshRows: Rows, freshStatus: Status): Boolean =
        current && indexedRows == freshRows && indexedStatus == freshStatus

    /** A continuation is not exempt from current visibility. Strip/re-project *both*
     * previously shown and new leaves against the same fresh privacy snapshot. */
    fun <T> privacyPage(prefix: List<T>, next: List<T>, allowed: (T) -> Boolean, unlabelled: (T) -> T): List<T> =
        (prefix.asSequence() + next.asSequence()).filter(allowed).map(unlabelled).toList()

    fun <T> leafMatches(calls: List<T>, children: (T) -> List<T>?, predicate: (T) -> Boolean): List<T> =
        calls.flatMap { children(it) ?: listOf(it) }.filter(predicate)

    fun filteredLeaves(calls: List<RecentCall>, predicate: (RecentCall) -> Boolean): List<RecentCall> =
        leafMatches(calls, { it.groupedCalls }, predicate).map { it.copy(groupedCalls = null) }

    fun exactSelector(values: List<Pair<String, String?>>): Pair<String, Array<String>> =
        values.joinToString(" AND ") { (column, value) -> if (value == null) "$column IS NULL" else "$column = ?" } to
            values.mapNotNull { it.second }.toTypedArray()

    fun liveIdentity(identity: HistoryIdentity?): HistoryIdentity.Live? = identity as? HistoryIdentity.Live
}

/** Exact target matching for a large call log. The provider's fuzzy number
 * filter cannot prove identity. Normalize each distinct visible spelling once,
 * including null results, before constructing any matching row objects. */
internal class ExactHistoryNumberMatcher(private val selectedKey: String,
    private val normalize: (String) -> String?) {
    private val keys = HashMap<String, String?>()
    fun matches(number: String?): Boolean {
        if (number == null) return false
        val key = if (keys.containsKey(number)) keys[number] else normalize(number).also { keys[number] = it }
        return key == selectedKey
    }
}
