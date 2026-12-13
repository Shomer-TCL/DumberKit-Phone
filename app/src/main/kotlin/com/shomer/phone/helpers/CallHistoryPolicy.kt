package com.shomer.phone.helpers

import com.shomer.phone.models.HistoryIdentity
import com.shomer.phone.models.RecentCall

internal object CallHistoryPolicy {
    const val PRESENTATION_ALLOWED = 1

    fun visibleNumber(raw: String?, presentation: Int): String? =
        raw?.trim()?.takeIf { presentation == PRESENTATION_ALLOWED && it.isNotEmpty() &&
            it !in setOf("-1", "-2", "-3") && it.any(Char::isDigit) }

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

    fun <T> leafMatches(calls: List<T>, children: (T) -> List<T>?, predicate: (T) -> Boolean): List<T> =
        calls.flatMap { children(it) ?: listOf(it) }.filter(predicate)

    fun filteredLeaves(calls: List<RecentCall>, predicate: (RecentCall) -> Boolean): List<RecentCall> =
        leafMatches(calls, { it.groupedCalls }, predicate).map { it.copy(groupedCalls = null) }

    fun exactSelector(values: List<Pair<String, String?>>): Pair<String, Array<String>> =
        values.joinToString(" AND ") { (column, value) -> if (value == null) "$column IS NULL" else "$column = ?" } to
            values.mapNotNull { it.second }.toTypedArray()

    fun liveIdentity(identity: HistoryIdentity?): HistoryIdentity.Live? = identity as? HistoryIdentity.Live
}
