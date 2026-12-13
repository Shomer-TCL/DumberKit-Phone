package com.shomer.phone.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.shomer.phone.helpers.CallBackIdentity
import com.shomer.phone.helpers.CallBackLater

/** Private alarm target: the system boot receiver has no reminder-action authority. */
class CallBackLaterReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(CallBackLater.EXTRA_ID, 0L)
        if (id != 0L && intent.action == CallBackLater.ACTION_DUE &&
            intent.data == CallBackIdentity.uri(CallBackLater.ACTION_DUE, id)) {
            CallBackLater(context).showDue(id)
        }
    }
}

class CallBackBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED)
            return
        val pending = goAsync()
        Thread {
            try {
                CallBackLater(context.applicationContext).rescheduleAll()
            } finally {
                pending.finish()
            }
        }.start()
    }
}
