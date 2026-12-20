package com.shomer.phone.helpers

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NumberHistoryFocusTest {
    @Test fun nonemptyInitialResultCanMoveFocusOnce() {
        val focus = NumberHistoryFocus()
        assertTrue(focus.take(hasRows = true))
        assertFalse(focus.take(hasRows = true))
    }

    @Test fun lateRowsCannotInterruptAnEditorOrNavigation() {
        val focus = NumberHistoryFocus()
        focus.cancel()
        assertFalse(focus.take(hasRows = true))
    }

    @Test fun anEmptyResultDoesNotMoveFocusAwayFromTheButtons() {
        val focus = NumberHistoryFocus()
        assertFalse(focus.take(hasRows = false))
        assertFalse(focus.take(hasRows = true))
    }
}
