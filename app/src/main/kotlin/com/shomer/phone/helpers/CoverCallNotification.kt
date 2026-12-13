package com.shomer.phone.helpers

import android.telecom.Call

/** Private, display-only ringing signal for a future trusted ROM-side listener. */
internal object CoverCallNotification {
    const val EXTRA_VERSION = "com.shomer.phone.cover.VERSION"
    const val EXTRA_STATE = "com.shomer.phone.cover.STATE"
    const val VERSION = 1
    const val RINGING = "ringing"

    fun stateFor(state: Int): String? = if (state == Call.STATE_RINGING) RINGING else null

    /** If replacement publishing fails, do not leave an old caller or an ended ring on the cover. */
    fun shouldRetire(
        visibleCall: Any?,
        visibleState: Int?,
        currentCall: Any?,
        currentState: Int,
        identityUnchanged: Boolean,
        channelAvailable: Boolean
    ): Boolean = visibleCall != null && visibleState == Call.STATE_RINGING &&
        (visibleCall !== currentCall || currentState != Call.STATE_RINGING || !identityUnchanged || !channelAvailable)
}
