package com.shomer.phone.helpers

import android.content.Intent
import android.telecom.Call
import com.shomer.phone.extensions.getStateCompat
import java.util.UUID

/** The shade may still have an older card. No action is allowed to retarget to another call. */
internal object CallNotificationActions {
    const val EXTRA_TOKEN = "com.shomer.phone.NOTIFICATION_CALL_TOKEN"
    const val ACTION_ANSWER = "com.shomer.phone.action.NOTIFICATION_ANSWER"

    private data class Target(val token: String, val call: Call, val state: Int)
    private var target: Target? = null // Main thread only.
    private var issuedToken: String? = null

    fun bind(call: Call, state: Int): String {
        val previous = target
        if (previous?.call === call && previous.state == state) return previous.token
        return UUID.randomUUID().toString().also { token ->
            issuedToken = null
            target = Target(token, call, state)
        }
    }

    fun clear() {
        target = null
        issuedToken = null
    }

    fun acceptFromIntent(intent: Intent): Boolean {
        if (intent.action != ACTION_ANSWER) return false
        val token = intent.getStringExtra(EXTRA_TOKEN)
        intent.removeExtra(EXTRA_TOKEN)
        intent.action = null
        val bound = take(token) {
            it.state == Call.STATE_RINGING && CallManager.canAnswerWithoutEnding(it.call)
        } ?: return false
        return CallManager.acceptRinging(bound.call)
    }

    fun decline(token: String?): Boolean = take(token)?.let { CallManager.rejectExact(it.call) } == true

    private fun take(token: String?, allowed: (Target) -> Boolean = { true }): Target? {
        val bound = target ?: return null
        if (token != bound.token || token == issuedToken || !CallManager.isPrimaryLive(bound.call) ||
            bound.call.getStateCompat() != bound.state || !allowed(bound)
        ) return null
        issuedToken = token
        return bound
    }
}
