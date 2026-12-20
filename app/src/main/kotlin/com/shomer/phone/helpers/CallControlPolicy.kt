package com.shomer.phone.helpers

import android.telecom.Call

internal object CallControlPolicy {
    fun canToggleHold(state: Int, canHoldNow: Boolean): Boolean =
        canHoldNow && (state == Call.STATE_ACTIVE || state == Call.STATE_HOLDING)

    fun canSwap(primaryState: Int, otherState: Int, otherCanUnhold: Boolean): Boolean =
        primaryState == Call.STATE_ACTIVE && otherState == Call.STATE_HOLDING &&
            canToggleHold(otherState, otherCanUnhold)

    fun canMerge(state: Int, hasConferenceableCall: Boolean, canMergeConference: Boolean): Boolean =
        state == Call.STATE_ACTIVE && (hasConferenceableCall || canMergeConference)
}
