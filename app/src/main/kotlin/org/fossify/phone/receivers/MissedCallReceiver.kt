package org.fossify.phone.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telecom.TelecomManager
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.phone.helpers.MissedCallNotifier

/**
 * Android hands the missed-call count to the default phone app instead of showing its own notification when the app
 * has this receiver. A count of 0 means the missed calls were seen and the notification goes away.
 */
class MissedCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelecomManager.ACTION_SHOW_MISSED_CALLS_NOTIFICATION) {
            return
        }

        val count = intent.getIntExtra(TelecomManager.EXTRA_NOTIFICATION_COUNT, 0)
        val number = intent.getStringExtra(TelecomManager.EXTRA_NOTIFICATION_PHONE_NUMBER)
        val pending = goAsync()
        ensureBackgroundThread {
            try {
                MissedCallNotifier(context.applicationContext).show(count, number)
            } finally {
                pending.finish()
            }
        }
    }
}
