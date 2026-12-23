package com.shomer.phone.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.shomer.phone.helpers.MISSED_CALL_ACTION_DISMISS
import com.shomer.phone.helpers.MissedCallNotifier

/** The user swiped the missed-call card away or cleared all notifications. */
class MissedCallDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != MISSED_CALL_ACTION_DISMISS) return
        val pending = goAsync()
        MissedCallNotifier(context).acknowledge(intent.getStringExtra(MissedCallNotifier.EXTRA_EVENT),
            MissedCallNotifier.coverOf(intent)) { pending.finish() }
    }
}
