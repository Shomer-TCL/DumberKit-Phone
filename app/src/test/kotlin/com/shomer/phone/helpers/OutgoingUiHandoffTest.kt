package com.shomer.phone.helpers

import org.junit.Assert.*
import org.junit.Test

class OutgoingUiHandoffTest {
    @Test fun acceptedPlacementKeepsVisibleOriginUntilItsRealStop() {
        val handoff = OutgoingUiHandoff()
        assertEquals(OutgoingUiHandoff.Acceptance.KEEP_VISIBLE, handoff.accept(7, 7, true))
        assertTrue(handoff.owns(7))
        assertFalse(handoff.owns(8))
    }

    @Test fun placementCallbackAfterActualStopCanCloseOnlyThatDraft() {
        val handoff = OutgoingUiHandoff()
        assertEquals(OutgoingUiHandoff.Acceptance.CLOSE_STOPPED, handoff.accept(4, 4, false))
        assertTrue(handoff.owns(4))
        assertEquals(OutgoingUiHandoff.Acceptance.STALE, handoff.accept(4, 5, false))
        assertFalse(handoff.owns(5))
        handoff.clear()
        assertFalse(handoff.owns(4))
    }
}
