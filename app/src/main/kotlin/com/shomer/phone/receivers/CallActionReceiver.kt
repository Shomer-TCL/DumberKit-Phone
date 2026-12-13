package com.shomer.phone.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.shomer.phone.helpers.CallNotificationActions
import com.shomer.phone.helpers.DECLINE_CALL

/** Decline/end does not open an activity. Answer opens its UI directly from the notification. */
class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == DECLINE_CALL) {
            CallNotificationActions.decline(intent.getStringExtra(CallNotificationActions.EXTRA_TOKEN))
        }
    }
}
