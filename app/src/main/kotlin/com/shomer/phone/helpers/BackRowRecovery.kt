package com.shomer.phone.helpers

/** Back may try to focus the first real row once, but never trap the user in a changing list. */
internal class BackRowRecovery {
    private var tried = false

    fun reset() { tried = false }

    fun handle(needsFirstRow: Boolean, requestFocus: () -> Boolean): Boolean {
        if (!needsFirstRow || tried) {
            reset()
            return false
        }
        return requestFocus().also { tried = it }
    }
}
