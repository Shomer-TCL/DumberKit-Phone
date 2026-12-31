package com.shomer.phone.helpers

import com.shomer.phone.helpers.CarrierVoicemailDiagnostics as Diag
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CarrierVoicemailDiagnosticsTest {
    @Test fun fixedEventHistoryIsBoundedAndRejectsUnknownTokens() {
        var saved: String? = "private-phone-5550123,RECEIVER_ARRIVED"
        repeat(100) { saved = Diag.boundedHistory(saved, Event.MWI_INITIAL_OFF) }
        assertEquals(64, Diag.safeHistory(saved).size)
        assertFalse(saved.orEmpty().contains("5550123"))
        assertEquals(listOf(Event.RECEIVER_ARRIVED), Diag.safeHistory("unknown,RECEIVER_ARRIVED"))
    }
    @Test fun countersSaturateNeverOverflow() {
        assertEquals(1, Diag.boundedCount(-2))
        assertEquals(1, Diag.boundedCount(0))
        assertEquals(9999, Diag.boundedCount(Int.MAX_VALUE))
    }
}
