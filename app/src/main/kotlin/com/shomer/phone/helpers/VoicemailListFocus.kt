package com.shomer.phone.helpers

/** A refreshed inbox can add or remove rows above the voicemail being viewed. */
internal object VoicemailListFocus {
    fun <T> restoredIndex(rows: List<T>, messageId: Long?, idOf: (T) -> Long): Int? {
        if (messageId == null) return null
        return rows.indexOfFirst { idOf(it) == messageId }.takeIf { it >= 0 }
    }
}
