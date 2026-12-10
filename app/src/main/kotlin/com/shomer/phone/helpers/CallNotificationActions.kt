package com.shomer.phone.helpers

import android.telecom.Call
import com.shomer.phone.extensions.getStateCompat
import java.util.UUID

/** A still-visible notification can outlive its call during a Telecom transition. */
internal object CallNotificationActions {
    const val EXTRA_TOKEN = "com.shomer.phone.NOTIFICATION_CALL_TOKEN"

    private data class Target(val token: String, val call: Call, val state: Int)
    private var target: Target? = null // Main thread only.

    fun bind(call: Call, state: Int): String = UUID.randomUUID().toString().also { token ->
        target = Target(token, call, state)
    }

    fun clear() {
        target = null
    }

    fun isCurrent(token: String?): Boolean {
        val bound = target ?: return false
        val current = CallManager.getPrimaryCall()
        return token == bound.token && CallNotificationPolicy.matchesLiveCall(
            bound.call, bound.state, current, current.getStateCompat()
        )
    }
}
