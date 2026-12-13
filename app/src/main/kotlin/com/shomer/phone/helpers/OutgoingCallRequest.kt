package com.shomer.phone.helpers

import android.os.SystemClock
import android.telecom.PhoneAccountHandle
import java.util.UUID

/** One-use launch transfer between activities; never resurrect a dispatch after process recreation. */
internal object OutgoingCallRequest {
    const val EXTRA_TOKEN = "com.shomer.phone.extra.OUTGOING_REQUEST"

    data class Request(val number: String, val mode: OutgoingDialPolicy.Mode,
        val handle: PhoneAccountHandle?, val onSubmitted: (() -> Unit)?)
    private val requests = OutgoingRequestVault<Request>(SystemClock::uptimeMillis) { UUID.randomUUID().toString() }

    fun offer(request: Request): String = requests.offer(request.number, request)
    fun claim(token: String, number: String): Request? = requests.claim(token, number)
    fun cancel(token: String) = requests.cancel(token)
}
