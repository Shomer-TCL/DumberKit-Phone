package com.shomer.phone.helpers

import org.junit.Assert.*
import org.junit.Test

class MessageKeyHandoffTest {
    @Test fun firstDepartureOwnsRecipientNotRawSearchDigitsAfterTeardown() {
        val handoff = MessageKeyHandoff<String>()
        handoff.remember("contact:2025550101", 100)
        handoff.remember("raw:2273", 101)
        assertEquals("contact:2025550101", handoff.claim("raw:2273", 120))
        assertNull(handoff.claim("raw:2273", 121))
    }

    @Test fun unresolvedDepartureIsNeverReinterpretedAsRawFocus() {
        val handoff = MessageKeyHandoff<String>()
        handoff.remember("unavailable", 100)
        assertEquals("unavailable", handoff.claim("raw:2273", 120))
    }

    @Test fun expiryAndClockAnomalyFailClosedEvenWhenInputNowHasFocus() {
        val handoff = MessageKeyHandoff<String>()
        handoff.remember("contact", 100)
        assertNull(handoff.claim("raw", 5_101))
        handoff.reset()
        handoff.remember("contact", 100)
        assertNull(handoff.claim("raw", 99))
        handoff.reset()
        handoff.remember("contact", 100)
        handoff.expire(5_101)
        assertNull(handoff.claim("raw", 5_102))
    }

    @Test fun genuineActiveRawAndFreshSessionCanClaimButUncapturedPauseCannot() {
        val handoff = MessageKeyHandoff<String>()
        assertNull(handoff.claim(null, 100))
        assertNull(handoff.claim("raw", 101))
        handoff.reset()
        assertEquals("raw", handoff.claim("raw", 102))
        handoff.reset()
        handoff.remember("contact", 103)
        assertEquals("contact", handoff.claim(null, 5_103))
    }
}
