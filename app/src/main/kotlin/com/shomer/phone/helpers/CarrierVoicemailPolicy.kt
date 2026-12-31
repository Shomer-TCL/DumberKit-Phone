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

    // -1 means no supplied count. Stock TCL treats the 0xff/overflow sentinel as generic rather than reporting 255+ messages.
    fun displayCount(count: Int?): Int = when {
        count == null || count >= 255 -> -1
        else -> count
    }
    fun current(token: String?, saved: String?): Boolean = token != null && token == saved
}
