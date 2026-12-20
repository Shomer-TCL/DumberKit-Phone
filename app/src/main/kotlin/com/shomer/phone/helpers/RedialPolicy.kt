package com.shomer.phone.helpers

import android.provider.CallLog.Calls

internal data class RedialEntry(val number: String?, val type: Int, val presentation: Int)

internal object RedialPolicy {
    /** Input is ordered newest first by Android's call-log provider. */
    fun lastOutgoing(
        entries: Sequence<RedialEntry>,
        isExcludedNumber: (String) -> Boolean
    ): String? = entries.firstNotNullOfOrNull { entry ->
        val n = entry.number?.trim()
        if (entry.type == Calls.OUTGOING_TYPE && entry.presentation == Calls.PRESENTATION_ALLOWED &&
            n != null && n.any { it in '0'..'9' } && n.all { it in "0123456789+-.() " } &&
            n !in setOf("-1", "-2", "-3") && !isExcludedNumber(n)) n else null
    }
}

/** Any new request, edit (even back to empty), or activity pause invalidates older results. */
internal class RedialRequest {
    private var generation = 0L
    fun begin(): Long = ++generation
    fun invalidate() { generation++ }
    fun canFill(request: Long, input: String, screenActive: Boolean): Boolean =
        request == generation && input.isEmpty() && screenActive
}
