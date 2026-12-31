package com.shomer.phone.helpers

/** The modem/carrier, not the visual voicemail database, is the authority for traditional voicemail. */
internal object CarrierVoicemailPolicy {
    enum class Decision { IGNORE, CLEAR, POST_NEW, POST_REFRESH }
    fun decision(count: Int, refresh: Boolean, dismissed: Boolean): Decision = when {
        count < -1 -> Decision.IGNORE
        count == 0 -> Decision.CLEAR
        refresh && dismissed -> Decision.IGNORE
        refresh -> Decision.POST_REFRESH
        else -> Decision.POST_NEW
    }

    // -1 means the carrier has not supplied a count, not that the mailbox is empty.
    fun displayCount(count: Int?): Int = (count ?: -1).coerceAtMost(999)
    fun current(token: String?, saved: String?): Boolean = token != null && token == saved
}
