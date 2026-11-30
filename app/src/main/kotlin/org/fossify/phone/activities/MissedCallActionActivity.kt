package org.fossify.phone.activities

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import org.fossify.commons.extensions.launchSendSMSIntent
import org.fossify.commons.extensions.notificationManager
import org.fossify.phone.extensions.clearMissedCalls
import org.fossify.phone.helpers.*

/** Runs a button of the missed-call notification and closes; it shows nothing itself. */
class MissedCallActionActivity : SimpleActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        notificationManager.cancel(MissedCallNotifier.NOTIFICATION_ID)
        clearMissedCalls()

        val number = intent.getStringExtra(EXTRA_MISSED_NUMBER)
        try {
            when (intent.action) {
                MISSED_CALL_ACTION_CALL_BACK -> if (!number.isNullOrEmpty()) {
                    startActivity(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null)).setClass(this, DialerActivity::class.java))
                }

                MISSED_CALL_ACTION_MESSAGE -> if (!number.isNullOrEmpty()) {
                    launchSendSMSIntent(number)
                }

                else -> startActivity(Intent(this, MainActivity::class.java).apply {
                    putExtra(EXTRA_SHOW_MISSED_CALLS, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                })
            }
        } catch (ignored: Exception) {
        }
        finish()
    }
}
