package com.shomer.phone.helpers

import android.telecom.Call

/** The notification represents Telecom's primary live call, not the last callback to arrive. */
internal class CallNotificationPolicy {
    enum class Refresh { UPDATE, KEEP, CLEAR }

    private var generation = 0L
    fun beginRefresh(): Long = ++generation

    // Contact lookups can finish after an update, a call swap, or service teardown.
    fun shouldPublish(request: Long, call: Any?, state: Int, currentCall: Any?, currentState: Int): Boolean =
        request == generation && matchesLiveCall(call, state, currentCall, currentState)

    companion object {
        fun isLive(state: Int): Boolean =
            state != Call.STATE_DISCONNECTING && state != Call.STATE_DISCONNECTED

        fun matchesLiveCall(call: Any?, state: Int, currentCall: Any?, currentState: Int): Boolean =
            call != null && call === currentCall && state == currentState && isLive(currentState)

        fun refresh(primaryState: Int, hasLiveCall: Boolean): Refresh = when {
            !hasLiveCall -> Refresh.CLEAR
            isLive(primaryState) -> Refresh.UPDATE
            // The primary may still be the ending call until Telecom promotes/removes it.
            // Keep the card visible in that gap rather than flashing it off and back on.
            else -> Refresh.KEEP
        }
    }
}
