package com.shomer.phone.helpers

/** A delayed request is valid only for the screen, adapter and input that created it. */
internal class FocusRetryState<T : Any>(private val adapter: T, private val itemId: Long?) {
    private var cancelled = false
    private var hadWindowFocus = false

    fun invalidate() { cancelled = true }

    fun canContinue(adapterNow: T?, itemIdNow: Long?, viewAvailable: Boolean): Boolean =
        !cancelled && viewAvailable && adapter === adapterNow && itemId == itemIdNow

    // A request made during a modal dismissal may legitimately start before the window regains focus.
    fun windowFocusChanged(focused: Boolean) {
        if (focused) hadWindowFocus = true else if (hadWindowFocus) invalidate()
    }

    fun mayRequestFocus(focused: Boolean): Boolean = !cancelled && focused
}
