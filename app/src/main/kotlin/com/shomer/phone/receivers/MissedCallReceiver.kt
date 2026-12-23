package com.shomer.phone.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telecom.TelecomManager
import com.shomer.phone.extensions.isOwnDefaultDialer
import com.shomer.phone.helpers.MissedCallNotifier

/** Android 11 declares this a protected Telecom broadcast. */
class MissedCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelecomManager.ACTION_SHOW_MISSED_CALLS_NOTIFICATION) return
        val notifier = MissedCallNotifier(context)
        if (!runCatching { context.isOwnDefaultDialer() }.getOrDefault(false)) {
            notifier.show(0, null)
            return
        }
        // Stay alive until the card carries the exact calls it covers.
        val pending = goAsync()
        notifier.show(
            intent.getIntExtra(TelecomManager.EXTRA_NOTIFICATION_COUNT, 0),
            intent.getStringExtra(TelecomManager.EXTRA_NOTIFICATION_PHONE_NUMBER)
        ) { pending.finish() }
    }
}
