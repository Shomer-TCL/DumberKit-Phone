package com.shomer.phone.helpers

import android.telecom.Call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverCallNotificationTest {
    @Test fun onlyTelecomRingingGetsTheVersionedCoverSignal() {
        assertEquals(1, CoverCallNotification.VERSION)
        assertEquals("com.shomer.phone.cover.VERSION", CoverCallNotification.EXTRA_VERSION)
        assertEquals("com.shomer.phone.cover.STATE", CoverCallNotification.EXTRA_STATE)
        assertEquals("ringing", CoverCallNotification.stateFor(Call.STATE_RINGING))
        listOf(Call.STATE_NEW, Call.STATE_CONNECTING, Call.STATE_DIALING, Call.STATE_SELECT_PHONE_ACCOUNT,
            Call.STATE_ACTIVE, Call.STATE_HOLDING, Call.STATE_DISCONNECTING, Call.STATE_DISCONNECTED)
            .forEach { assertNull(CoverCallNotification.stateFor(it)) }
    }

    @Test fun endedOrReplacedRingCannotOutliveAFailedReplacement() {
        val old = Any()
        assertTrue(CoverCallNotification.shouldRetire(old, Call.STATE_RINGING, old, Call.STATE_ACTIVE, true, true))
        assertTrue(CoverCallNotification.shouldRetire(old, Call.STATE_RINGING, null, Call.STATE_DISCONNECTED, true, true))
        assertTrue(CoverCallNotification.shouldRetire(old, Call.STATE_RINGING, Any(), Call.STATE_RINGING, true, true))
        assertFalse(CoverCallNotification.shouldRetire(old, Call.STATE_ACTIVE, Any(), Call.STATE_RINGING, true, true))
    }

    @Test fun onlyTheSameReadableRingWithTheSamePresentationMayBeKept() {
        val call = Any()
        assertFalse(CoverCallNotification.shouldRetire(call, Call.STATE_RINGING, call, Call.STATE_RINGING, true, true))
        assertTrue(CoverCallNotification.shouldRetire(call, Call.STATE_RINGING, call, Call.STATE_RINGING, false, true))
        assertTrue(CoverCallNotification.shouldRetire(call, Call.STATE_RINGING, call, Call.STATE_RINGING, true, false))
    }
}
