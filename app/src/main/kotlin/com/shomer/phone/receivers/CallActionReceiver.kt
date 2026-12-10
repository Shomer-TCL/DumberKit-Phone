package com.shomer.phone.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.shomer.phone.activities.CallActivity
import com.shomer.phone.helpers.ACCEPT_CALL
import com.shomer.phone.helpers.CallManager
import com.shomer.phone.helpers.CallNotificationActions
import com.shomer.phone.helpers.DECLINE_CALL

class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!CallNotificationActions.isCurrent(intent.getStringExtra(CallNotificationActions.EXTRA_TOKEN))) return
        when (intent.action) {
            ACCEPT_CALL -> {
                context.startActivity(CallActivity.getStartIntent(context))
                CallManager.accept()
            }

            DECLINE_CALL -> CallManager.reject()
        }
    }
}
