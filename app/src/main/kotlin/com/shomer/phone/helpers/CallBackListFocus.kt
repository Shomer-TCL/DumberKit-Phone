package com.shomer.phone.helpers

/** Focus only. A later action must still use the exact reminder selected from the refreshed list. */
internal data class CallBackListFocus(val reminderId: Long, val previousPosition: Int) {
    fun <T> restoredIndex(rows: List<T>, idOf: (T) -> Long): Int {
        if (rows.isEmpty()) return -1
        val exact = rows.indexOfFirst { idOf(it) == reminderId }
        return if (exact >= 0) exact else previousPosition.coerceIn(rows.indices)
    }
}
