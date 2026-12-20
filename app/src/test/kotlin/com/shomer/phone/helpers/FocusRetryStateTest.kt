package com.shomer.phone.helpers

import org.junit.Assert.*
import org.junit.Test

class FocusRetryStateTest {
    private val adapter = Any()

    @Test fun changedAdapterItemOrScreenSupersedesNumericTarget() {
        val request = FocusRetryState(adapter, 42)
        assertTrue(request.canContinue(adapter, 42, true))
        assertFalse(request.canContinue(Any(), 42, true))
        assertFalse(request.canContinue(adapter, 43, true))
        assertFalse(request.canContinue(adapter, 42, false))
    }

    @Test fun explicitNavigationOrDataEventInvalidatesEvenSameAdapterAndId() {
        val request = FocusRetryState(adapter, 42)
        request.invalidate()
        assertFalse(request.canContinue(adapter, 42, true))
        assertFalse(request.mayRequestFocus(true))
    }

    @Test fun aRetryFromDialogDismissWaitsForFirstWindowFocusButNeverReplaysAfterLosingIt() {
        val request = FocusRetryState(adapter, 42)
        request.windowFocusChanged(false)
        assertTrue(request.canContinue(adapter, 42, true))
        assertFalse(request.mayRequestFocus(false))
        request.windowFocusChanged(true)
        assertTrue(request.mayRequestFocus(true))
        request.windowFocusChanged(false)
        request.windowFocusChanged(true)
        assertFalse(request.mayRequestFocus(true))
    }
}
