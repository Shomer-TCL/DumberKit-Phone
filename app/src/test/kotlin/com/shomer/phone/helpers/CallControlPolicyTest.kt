package com.shomer.phone.helpers

import android.telecom.Call
import com.shomer.phone.helpers.CallControlPolicy.Hold
import org.junit.Assert.*
import org.junit.Test

class CallControlPolicyTest {
    private fun hold(state: Int, holdable: Boolean = false, emergency: Boolean = false, refused: Boolean = false) =
        CallControlPolicy.hold(state, holdable, emergency, refused)

    @Test fun holdIsOfferedOnAConnectedCallEvenWhenTheCarrierSettingsDontReportIt() {
        assertEquals(Hold.READY, hold(Call.STATE_ACTIVE, holdable = true))
        assertEquals(Hold.READY, hold(Call.STATE_ACTIVE))
        assertEquals(Hold.REFUSED, hold(Call.STATE_ACTIVE, refused = true))
        assertEquals(Hold.READY, hold(Call.STATE_ACTIVE, holdable = true, refused = true))
        assertEquals(Hold.EMERGENCY, hold(Call.STATE_ACTIVE, emergency = true))
    }

    @Test fun aHeldCallCanAlwaysBeResumedAndOtherStatesCantBeHeld() {
        for (holdable in listOf(true, false)) {
            assertEquals(Hold.READY, hold(Call.STATE_HOLDING, holdable, emergency = true, refused = true))
            for (state in listOf(Call.STATE_RINGING, Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_DISCONNECTED))
                assertEquals(Hold.NOT_CONNECTED, hold(state, holdable))
        }
    }

    @Test fun anotherCallNeverRisksOneThatTelecomWouldEnd() {
        fun survives(holdable: Boolean = false, same: Boolean = false, emergency: Boolean = false, refused: Boolean = false) =
            CallControlPolicy.survivesOtherCall(holdable, same, emergency, refused)
        assertTrue(survives(holdable = true))
        assertTrue(survives(same = true))
        assertFalse(survives())
        assertFalse(survives(same = true, emergency = true))
        assertFalse(survives(same = true, refused = true))
    }

    @Test fun swapRequiresAnActiveCallThatSurvivesAndAHeldCall() {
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
