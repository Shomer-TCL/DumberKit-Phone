package com.shomer.phone.helpers

import android.provider.CallLog.Calls
import org.junit.Assert.*
import org.junit.Test

class RedialPolicyTest {
    private fun row(number: String?, type: Int = Calls.OUTGOING_TYPE, presentation: Int = Calls.PRESENTATION_ALLOWED) =
        RedialEntry(number, type, presentation)

    @Test fun findsLatestOutgoingEvenAfterManyMissedAndIncomingCalls() {
        val history = sequence {
            repeat(100) { yield(row("5550100", Calls.MISSED_TYPE)) }
            yield(row("5550101", Calls.INCOMING_TYPE))
            yield(row("+1 (202) 555-0102"))
            yield(row("5550103"))
        }
        assertEquals("+1 (202) 555-0102", RedialPolicy.lastOutgoing(history) { false })
    }

    @Test fun skipsPrivateAndSpecialEntriesAndBlockedOrEmergencyNumbers() {
        val history = sequenceOf(
            row("5550100", presentation = Calls.PRESENTATION_RESTRICTED),
            row(null), row("   "), row("-1"), row("-2"), row("-3"), row("*123#"),
            row("5550101,12"), row("911"), row("5550102"), row("5550103")
        )
        assertEquals("5550103", RedialPolicy.lastOutgoing(history) { it == "911" || it == "5550102" })
    }

    @Test fun noOutgoingNeverFallsBackToIncomingOrMissed() {
        val history = sequenceOf(row("5550100", Calls.MISSED_TYPE), row("5550101", Calls.INCOMING_TYPE))
        assertNull(RedialPolicy.lastOutgoing(history) { false })
    }

    @Test fun newestRequestCanFillOnlyEmptyActiveInput() {
        val policy = RedialRequest()
        val older = policy.begin()
        val latest = policy.begin()
        assertFalse(policy.canFill(older, "", true))
        assertFalse(policy.canFill(latest, "12", true))
        assertFalse(policy.canFill(latest, "", false))
        assertTrue(policy.canFill(latest, "", true))
    }

    @Test fun editBackToEmptyOrPauseDoesNotRevivePendingResult() {
        val policy = RedialRequest()
        val beforeEdit = policy.begin()
        policy.invalidate()
        assertFalse(policy.canFill(beforeEdit, "", true))
        val beforePause = policy.begin()
        policy.invalidate()
        assertFalse(policy.canFill(beforePause, "", true))
    }
}
