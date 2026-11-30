package org.fossify.phone.models

import org.fossify.commons.helpers.DAY_SECONDS

sealed class CallLogItem {
    data class Date(
        val timestamp: Long,
        val dayCode: String,
    ) : CallLogItem()

    fun getItemId(): Int {
        return when (this) {
            // The headers are grouped by the local day (dayCode, yyyy-MM-dd), so their ID must come from that day too:
            // counting days in UTC gave two local days the same ID east of UTC (e.g. UTC+8 before 08:00), and the
            // list crashed with "Two different ViewHolders have the same stable ID" (issue #4).
            is Date -> -(dayCode.filter { it.isDigit() }.toIntOrNull() ?: (timestamp / (DAY_SECONDS * 1000L)).toInt())
            is RecentCall -> id
        }
    }
}
