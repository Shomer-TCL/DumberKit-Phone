package com.shomer.phone.helpers

/** Presentation-only return focus; it never selects the target of a provider action. */
internal data class BlockedListFocus(val rowId: Long, val priorPosition: Int) {
    fun <T> restore(rows: List<T>, idOf: (T) -> Long): Int? {
        if (rows.isEmpty()) return null
        val same = rows.indexOfFirst { idOf(it) == rowId }
        return if (same >= 0) same else priorPosition.coerceIn(rows.indices)
    }
}
