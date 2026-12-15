package com.shomer.phone.helpers

/** The posted initial letter should not undo a keypad move made before layout. */
internal class LetterPickerInitialFocus {
    private var pending = true

    fun cancel() { pending = false }

    fun take(windowStillOpen: Boolean): Boolean {
        val result = pending && windowStillOpen
        cancel()
        return result
    }
}
