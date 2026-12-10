package com.shomer.phone.helpers

import android.view.KeyEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LetterPickerKeyTest {
    @Test fun freshPressAdvancesOnceWhileRepeatsAndReleaseDoNot() {
        assertTrue(LetterPickerKey.shouldAdvance(KeyEvent.ACTION_DOWN, 0, false))
        assertFalse(LetterPickerKey.shouldAdvance(KeyEvent.ACTION_DOWN, 1, false))
        assertFalse(LetterPickerKey.shouldAdvance(KeyEvent.ACTION_DOWN, 8, false))
        assertFalse(LetterPickerKey.shouldAdvance(KeyEvent.ACTION_UP, 0, false))
        assertTrue(LetterPickerKey.shouldAdvance(KeyEvent.ACTION_DOWN, 0, false))
    }

    @Test fun cancelledPressCannotAdvanceTheSelection() {
        assertFalse(LetterPickerKey.shouldAdvance(KeyEvent.ACTION_DOWN, 0, true))
    }
}
