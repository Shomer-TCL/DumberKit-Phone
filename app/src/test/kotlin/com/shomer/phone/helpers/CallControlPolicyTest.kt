package com.shomer.phone.helpers

import android.telecom.Call
import org.junit.Assert.*
import org.junit.Test

class CallControlPolicyTest {
    @Test fun holdAndResumeRequireCurrentCapabilityAndSuitableState() {
        assertTrue(CallControlPolicy.canToggleHold(Call.STATE_ACTIVE, true))
        assertTrue(CallControlPolicy.canToggleHold(Call.STATE_HOLDING, true))
        assertFalse(CallControlPolicy.canToggleHold(Call.STATE_ACTIVE, false))
        assertFalse(CallControlPolicy.canToggleHold(Call.STATE_HOLDING, false))
        assertFalse(CallControlPolicy.canToggleHold(Call.STATE_RINGING, true))
        assertFalse(CallControlPolicy.canToggleHold(Call.STATE_DISCONNECTED, true))
    }

    @Test fun swapRequiresAnActiveCallAndAResumableHeldCall() {
        assertTrue(CallControlPolicy.canSwap(Call.STATE_ACTIVE, Call.STATE_HOLDING, true))
        assertFalse(CallControlPolicy.canSwap(Call.STATE_ACTIVE, Call.STATE_HOLDING, false))
        assertFalse(CallControlPolicy.canSwap(Call.STATE_ACTIVE, Call.STATE_RINGING, true))
        assertFalse(CallControlPolicy.canSwap(Call.STATE_RINGING, Call.STATE_HOLDING, true))
    }

    @Test fun mergeRequiresAnActiveCallAndATelecomOfferedMergePath() {
        assertTrue(CallControlPolicy.canMerge(Call.STATE_ACTIVE, true, false))
        assertTrue(CallControlPolicy.canMerge(Call.STATE_ACTIVE, false, true))
        assertFalse(CallControlPolicy.canMerge(Call.STATE_ACTIVE, false, false))
        assertFalse(CallControlPolicy.canMerge(Call.STATE_DISCONNECTED, true, true))
    }
}
