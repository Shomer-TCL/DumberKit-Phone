package com.shomer.phone.helpers

/** Tracks UI work tied to an exact Telecom call and rejects delayed, out-of-order completions. */
internal class CallUiTarget<T : Any> {
    private var target: T? = null
    var generation: Long = 0
        private set

    fun update(next: T?): Boolean {
        if (target === next) return false
        target = next
        generation++
        return true
    }

    fun matches(request: Long, expected: T, currentlyDisplayed: T?): Boolean =
        request == generation && target === expected && currentlyDisplayed === expected
}
