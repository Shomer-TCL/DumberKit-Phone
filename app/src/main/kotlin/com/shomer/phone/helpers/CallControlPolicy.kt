package com.shomer.phone.helpers

import android.telecom.Call

internal object CallControlPolicy {
    /** What Hold can do for a call, and if nothing, why. */
    enum class Hold { READY, NOT_CONNECTED, EMERGENCY, REFUSED }

    /**
     * Several carriers' settings (Verizon and the brands on its network) make Android report that a call can't be
     * held, although Android still passes a hold request on to the network. So a missing capability alone hides
     * nothing: Hold is offered until the network has turned it down for this call. A held call can always be resumed.
     */
    fun hold(state: Int, reportedHoldable: Boolean, emergency: Boolean, refused: Boolean): Hold = when {
        state == Call.STATE_HOLDING -> Hold.READY
        state != Call.STATE_ACTIVE -> Hold.NOT_CONNECTED
        reportedHoldable -> Hold.READY
        emergency -> Hold.EMERGENCY
        refused -> Hold.REFUSED
        else -> Hold.READY
    }

    /**
     * Whether taking another call can leave this one on hold. Without the capability Telecom ends a call that belongs
     * to a different account, but leaves it to the same phone line to hold its own first call.
     */
    fun survivesOtherCall(reportedHoldable: Boolean, sameAccount: Boolean, emergency: Boolean, refused: Boolean): Boolean =
        reportedHoldable || (sameAccount && !emergency && !refused)

    fun canSwap(primaryState: Int, otherState: Int, primarySurvives: Boolean): Boolean =
        primaryState == Call.STATE_ACTIVE && otherState == Call.STATE_HOLDING && primarySurvives

    fun canMerge(state: Int, hasConferenceableCall: Boolean, canMergeConference: Boolean): Boolean =
        state == Call.STATE_ACTIVE && (hasConferenceableCall || canMergeConference)
}
