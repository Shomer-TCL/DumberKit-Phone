package com.shomer.phone.helpers

import com.shomer.phone.helpers.CarrierVoicemailPolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarrierVoicemailPolicyTest {
    @Test fun distinguishesZeroUnknownAndInvalidCounts() {
        assertEquals(-1, CarrierVoicemailPolicy.displayCount(null))
        assertEquals(-1, CarrierVoicemailPolicy.displayCount(-1))
        assertEquals(254, CarrierVoicemailPolicy.displayCount(254))
        assertEquals(-1, CarrierVoicemailPolicy.displayCount(255))
        assertEquals(-1, CarrierVoicemailPolicy.displayCount(256))
        assertEquals(-1, CarrierVoicemailPolicy.displayCount(Int.MAX_VALUE))
        assertEquals(Decision.POST_NEW, CarrierVoicemailPolicy.decision(CarrierVoicemailPolicy.displayCount(255), false, false))
        assertEquals(Decision.IGNORE, CarrierVoicemailPolicy.decision(-2, false, false))
        assertEquals(Decision.CLEAR, CarrierVoicemailPolicy.decision(0, false, false))
        assertEquals(Decision.CLEAR, CarrierVoicemailPolicy.decision(0, true, true))
        assertEquals(Decision.POST_NEW, CarrierVoicemailPolicy.decision(-1, false, false))
    }

    @Test fun dismissedIsNotResurrectedByRefreshButNewCarrierEventIsShown() {
        assertEquals(Decision.POST_REFRESH, CarrierVoicemailPolicy.decision(2, true, false))
        assertEquals(Decision.IGNORE, CarrierVoicemailPolicy.decision(2, true, true))
        assertEquals(Decision.POST_NEW, CarrierVoicemailPolicy.decision(2, false, true))
        assertEquals(Decision.POST_NEW, CarrierVoicemailPolicy.decision(-1, false, true))
    }

    @Test fun staleOrMissingEventTokenCannotConsumeCurrentNotice() {
        assertTrue(CarrierVoicemailPolicy.current("new", "new"))
        assertFalse(CarrierVoicemailPolicy.current("old", "new"))
        assertFalse(CarrierVoicemailPolicy.current(null, null))
    }
}
