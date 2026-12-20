package com.shomer.phone.helpers

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    @Test fun allTenAccessoryDigitsShareTheHandsetCycleButOperatorsDoNot() {
        for (digit in 0..9) {
            val handset = KeyEvent.KEYCODE_0 + digit
            val accessory = KeyEvent.KEYCODE_NUMPAD_0 + digit
            assertEquals(handset, LetterPickerKey.handsetDigitKey(handset))
            assertEquals(handset, LetterPickerKey.handsetDigitKey(accessory))
        }
        for (key in listOf(KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_NUMPAD_DOT,
            KeyEvent.KEYCODE_NUMPAD_ADD, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_STAR)) {
            assertNull(LetterPickerKey.handsetDigitKey(key))
        }
    }
}
