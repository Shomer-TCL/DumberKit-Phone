package com.shomer.phone.helpers

import android.telecom.Call
import com.shomer.phone.helpers.CallNotificationPolicy.Refresh
import org.junit.Assert.*
import org.junit.Test

class CallNotificationPolicyTest {
    @Test fun endingSecondaryKeepsUpdatingActiveOrRingingPrimary() {
        assertEquals(Refresh.UPDATE, CallNotificationPolicy.refresh(Call.STATE_ACTIVE, true))
        assertEquals(Refresh.UPDATE, CallNotificationPolicy.refresh(Call.STATE_RINGING, true))
    }

    @Test fun endingPrimaryKeepsCardUntilSurvivorIsPromoted() {
        assertEquals(Refresh.KEEP, CallNotificationPolicy.refresh(Call.STATE_DISCONNECTING, true))
        assertEquals(Refresh.KEEP, CallNotificationPolicy.refresh(Call.STATE_DISCONNECTED, true))
        assertEquals(Refresh.UPDATE, CallNotificationPolicy.refresh(Call.STATE_HOLDING, true))
    }

    @Test fun finalEndedCallClearsCard() {
        assertFalse(CallNotificationPolicy.isLive(Call.STATE_DISCONNECTING))
        assertFalse(CallNotificationPolicy.isLive(Call.STATE_DISCONNECTED))
        assertEquals(Refresh.CLEAR, CallNotificationPolicy.refresh(Call.STATE_DISCONNECTING, false))
    }

    @Test fun sameStateOnDifferentCallCannotPublishStaleContact() {
        val policy = CallNotificationPolicy()
        val first = Any()
        val second = Any()
        val request = policy.beginRefresh()
        assertFalse(policy.shouldPublish(request, first, Call.STATE_ACTIVE, second, Call.STATE_ACTIVE))
        assertTrue(policy.shouldPublish(request, first, Call.STATE_ACTIVE, first, Call.STATE_ACTIVE))
    }

    @Test fun stateChangeOrCancellationInvalidatesOldContactLookup() {
        val policy = CallNotificationPolicy()
        val call = Any()
        val ringing = policy.beginRefresh()
        assertFalse(policy.shouldPublish(ringing, call, Call.STATE_RINGING, call, Call.STATE_ACTIVE))
        policy.beginRefresh()
        assertFalse(policy.shouldPublish(ringing, call, Call.STATE_RINGING, call, Call.STATE_RINGING))
    }
}
