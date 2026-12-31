package com.shomer.phone.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telecom.PhoneAccountHandle
import com.shomer.phone.helpers.CarrierVoicemailNotifier as Notice

/** Only the immutable private notification's delete action. Does not mark carrier messages read. */
class CarrierVoicemailDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runCatching {
            val account = intent.getParcelableExtra<PhoneAccountHandle>(Notice.EXTRA_ACCOUNT) ?: return
            Notice.dismiss(context, account, intent.getStringExtra(Notice.EXTRA_TOKEN))
        }
    }
}
