package com.shomer.phone.helpers

/** Read-only initial focus may assign once, and never after the user enters the note editor or navigates. */
internal class NumberHistoryFocus {
    private var pending = true

    fun cancel() { pending = false }

    fun take(hasRows: Boolean): Boolean {
        val result = pending && hasRows
        cancel()
        return result
    }
}
