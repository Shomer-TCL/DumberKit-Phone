package com.shomer.phone.helpers

internal fun missedDestination(number: String?): String? {
    val source = number?.trim()?.takeIf { it.length in 1..64 && !it.startsWith('-') } ?: return null
    if (source.any { it !in "0123456789+-(). " }) return null
    val compact = source.filter { it == '+' || it in '0'..'9' }
    return compact.takeIf { it.matches(Regex("\\+?[0-9]{1,32}")) }
}

/** An exact provider tally or a lower tally anchored to Telecom's reported newest call. Never guess the latest N. */
internal fun canAcknowledgeMissedSnapshot(reported: Int, found: Int, sourceHasNumber: Boolean, newestMatches: Boolean): Boolean {
    if (reported < 1 || found < 1 || found > reported) return false
    return if (sourceHasNumber) newestMatches else found == reported
}
