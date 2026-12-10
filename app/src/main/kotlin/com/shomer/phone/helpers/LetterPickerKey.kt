package com.shomer.phone.helpers

import android.view.KeyEvent

internal object LetterPickerKey {
    /** One cycle per physical press. Down repeats and key-up are consumed without advancing. */
    fun shouldAdvance(action: Int, repeatCount: Int, cancelled: Boolean): Boolean =
        action == KeyEvent.ACTION_DOWN && repeatCount == 0 && !cancelled
}
