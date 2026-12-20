package com.shomer.phone.dpad

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageStepOutcomeTest {
    @Test fun successfulFocusConsumesWithoutScrolling() {
        assertTrue(stepPageWithFocusFallback({ true }, { error("must not scroll") }, { error("must not recover") }))
    }

    @Test fun rejectedFocusFallsBackToScrollThenRecovery() {
        var moved = false
        var recovered = false
        assertTrue(stepPageWithFocusFallback({ false }, { moved = true; true }, { recovered = moved }))
        assertTrue(recovered)
    }

    @Test fun rejectedFocusAndClampedScrollLeaveTheArrowForNormalDispatch() {
        assertFalse(stepPageWithFocusFallback({ false }, { false }, { error("must not recover") }))
    }
}
