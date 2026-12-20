package com.shomer.phone.helpers

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LetterPickerInitialFocusTest {
    @Test fun selectedInitialCellCanReceiveFocusOnce() {
        val request = LetterPickerInitialFocus()
        assertTrue(request.take(windowStillOpen = true))
        assertFalse(request.take(windowStillOpen = true))
    }

    @Test fun earlyKeypadNavigationCancelsTheInitialPlacement() {
        val request = LetterPickerInitialFocus()
        request.cancel()
        assertFalse(request.take(windowStillOpen = true))
    }

    @Test fun aClosedOrReplacedDialogCannotReplayTheInitialFocus() {
        val request = LetterPickerInitialFocus()
        assertFalse(request.take(windowStillOpen = false))
        assertFalse(request.take(windowStillOpen = true))
    }
}
