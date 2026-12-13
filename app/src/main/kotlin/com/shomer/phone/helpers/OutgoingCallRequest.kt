package com.shomer.phone.helpers

import android.os.SystemClock
import android.telecom.PhoneAccountHandle
import java.util.UUID

/** One-use launch transfer between activities; never resurrect a dispatch after process recreation. */
internal object OutgoingCallRequest {
    const val EXTRA_TOKEN = "com.shomer.phone.extra.OUTGOING_REQUEST"

    data class Request(val number: String, val mode: OutgoingDialPolicy.Mode,
        val handle: PhoneAccountHandle?, val onSubmitted: (() -> Unit)?)
    private data class Entry(val number: String, val offeredAt: Long, val request: Request)
    private val entries = LinkedHashMap<String, Entry>()

    @Synchronized
    fun offer(request: Request): String {
        val now = SystemClock.uptimeMillis()
        entries.entries.removeAll { now - it.value.offeredAt !in 0..5_000L }
        if (entries.size >= 8) entries.remove(entries.keys.first())
        return UUID.randomUUID().toString().also { entries[it] = Entry(request.number, now, request) }
    }

    @Synchronized
    fun claim(token: String, number: String): Request? = entries.remove(token)?.takeIf {
        it.number == number && SystemClock.uptimeMillis() - it.offeredAt in 0..5_000L
    }?.request

    @Synchronized
    fun cancel(token: String) { entries.remove(token) }
}
