package com.shomer.phone.helpers

/** Main-thread ticket for a call-history search; workers carry the ticket without reading UI state. */
internal class RecentsSearchGeneration {
    private var value = 0L

    fun begin(): Long = ++value

    fun invalidate() {
        value++
    }

    fun isCurrent(ticket: Long): Boolean = ticket == value
}
