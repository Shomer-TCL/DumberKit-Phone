package com.shomer.phone.helpers

/** A refreshed inbox can add or remove rows above the voicemail being viewed. */
internal object VoicemailListFocus {
    fun <T> restoredIndex(
        rows: List<T>, messageId: Long?, afterDeletePosition: Int? = null, idOf: (T) -> Long
    ): Int? {
        if (messageId == null || rows.isEmpty()) return null
        val exact = rows.indexOfFirst { idOf(it) == messageId }
        // After an explicit delete flow, stay among the surviving messages, not on Call voicemail.
        return if (exact >= 0) exact else afterDeletePosition?.coerceIn(rows.indices)
    }
}
