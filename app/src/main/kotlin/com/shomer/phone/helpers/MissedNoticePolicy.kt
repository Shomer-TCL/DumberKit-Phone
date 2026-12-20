package com.shomer.phone.helpers

import java.util.UUID

/** A Telecom broadcast carries a versioned count, not a fresh query to clear call history. */
internal class MissedNoticePolicy(private val token: () -> String = { UUID.randomUUID().toString() }) {
    data class Event(val key: String, val count: Int, val number: String?)
    private var current: Event? = null
    private var destinationUsed = false

    fun receive(count: Int, number: String?): Event? {
        destinationUsed = false
        return (if (count > 0) Event(token(), count, number?.takeIf { count == 1 }) else null)
            .also { current = it }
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
