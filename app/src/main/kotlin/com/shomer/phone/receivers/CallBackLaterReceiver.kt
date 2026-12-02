package com.shomer.phone.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.shomer.phone.helpers.CallBackLater

/** Shows a "call back" reminder when its time comes, and sets the alarms again after a restart. */
class CallBackLaterReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            CallBackLater.ACTION_DUE -> CallBackLater(context).showDue(intent.getLongExtra(CallBackLater.EXTRA_ID, 0L))
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> CallBackLater(context).rescheduleAll()
        }
    }
}
