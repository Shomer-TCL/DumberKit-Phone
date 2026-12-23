package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeHoldHandoffTest {
    private var next = 0
    private fun handoff() = HomeHoldHandoff { "token-" + next++ }

    @Test
    fun aHeldDigitIsClaimedOnceWithItsToken() {
        val handoff = handoff()
        val token = handoff.offer(5, now = 1_000L)
        assertEquals(5, handoff.claim(token, now = 1_200L))
        assertNull(handoff.claim(token, now = 1_300L))
    }

    @Test
    fun onlyDigitsOneToNineAreOffered() {
        val handoff = handoff()
        assertNull(handoff.offer(0, now = 1L))
        assertNull(handoff.offer(10, now = 1L))
        assertNull(handoff.offer(-1, now = 1L))
        assertEquals(1, handoff.claim(handoff.offer(1, now = 1L), now = 2L))
        assertEquals(9, handoff.claim(handoff.offer(9, now = 1L), now = 2L))
    }

    @Test
    fun aMissingWrongOrOldTokenNeverPlacesACall() {
        val handoff = handoff()
        handoff.offer(3, now = 0L)
        assertNull(handoff.claim(null, now = 1L))
        assertNull(handoff.claim("forged", now = 1L))

        val late = handoff.offer(4, now = 0L)
        assertNull(handoff.claim(late, now = HomeHoldHandoff.MAX_AGE_MS + 1))
        assertNull(handoff.claim(late, now = 1L))
    }

    @Test
    fun aNewOfferReplacesTheOldOne() {
        val handoff = handoff()
        val first = handoff.offer(2, now = 0L)
        val second = handoff.offer(7, now = 10L)
        assertNull(handoff.claim(first, now = 20L))
        assertEquals(7, handoff.claim(second, now = 20L))
    }
}
