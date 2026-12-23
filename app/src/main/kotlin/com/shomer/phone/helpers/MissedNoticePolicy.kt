package com.shomer.phone.helpers

import java.util.UUID

/** Which card is the current one. A late lookup or an old card's button never acts for another card. */
internal class MissedNoticePolicy(private val token: () -> String = { UUID.randomUUID().toString() }) {
    data class Event(val key: String, val count: Int, val number: String?)
    private var current: Event? = null
    private var destinationUsed = false

    val currentKey get() = current?.key

    /** A new card, still without a number; none for a count of zero. */
    fun receive(count: Int): Event? {
        destinationUsed = false
        return (if (count > 0) Event(token(), count, null) else null).also { current = it }
    }

    /** The same card with what the call log says. Null when it is no longer the current one. */
    fun refine(key: String, count: Int, number: String?): Event? {
        if (current?.key != key) return null
        return Event(key, count, number?.takeIf { count == 1 }).also { current = it }
    }

    fun isCurrent(event: Event) = current === event

    fun dismiss(key: String?): Boolean {
        val event = current ?: return false
        if (event.key != key) return false
        current = null
        return true
    }

    fun takeDestination(key: String?): String? {
        val event = current ?: return null
        if (destinationUsed || key != event.key) return null
        val number = event.number ?: return null
        destinationUsed = true
        return number
    }
}
