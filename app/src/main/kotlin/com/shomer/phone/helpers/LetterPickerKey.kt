package com.shomer.phone.helpers

import android.view.KeyEvent

internal object LetterPickerKey {
    /** The handset row and an accessory numpad represent the same digit only inside the letter grid. */
    fun handsetDigitKey(keyCode: Int): Int? = when (keyCode) {
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> keyCode
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 ->
            KeyEvent.KEYCODE_0 + (keyCode - KeyEvent.KEYCODE_NUMPAD_0)
        else -> null
    }

    /** One cycle per physical press. Down repeats and key-up are consumed without advancing. */
    fun shouldAdvance(action: Int, repeatCount: Int, cancelled: Boolean): Boolean =
        action == KeyEvent.ACTION_DOWN && repeatCount == 0 && !cancelled
}
