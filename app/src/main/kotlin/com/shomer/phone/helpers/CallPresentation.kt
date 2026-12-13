package com.shomer.phone.helpers

/** Every modal and delayed finish belongs to one immutable in-call presentation generation. */
internal class CallPresentation<T : Any> {
    private var primary: T? = null
    private var secondary: T? = null
    private var state: Int? = null
    var generation = 0L
        private set

    fun update(call: T?, other: T?, state: Int?): Boolean {
        if (primary === call && secondary === other && this.state == state) return false
        primary = call
        secondary = other
        this.state = state
        generation++
        return true
    }

    fun matches(token: Long, call: T?, other: T?, state: Int?): Boolean =
        generation == token && primary === call && secondary === other && this.state == state
}
