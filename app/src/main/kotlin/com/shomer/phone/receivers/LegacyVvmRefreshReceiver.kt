package com.shomer.phone.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.shomer.phone.helpers.LegacyVvm

class LegacyVvmRefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
                "android.telecom.action.DEFAULT_DIALER_CHANGED")) {
            LegacyVvm.registerAll(context)
            com.shomer.phone.vvm.MailboxSync.requestAll(context)
        }
    }
}


/** Android's privileged telephony process may be a different UID from system_server. */
class LegacyVvmCarrierConfigReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == "android.telephony.action.CARRIER_CONFIG_CHANGED") {
            LegacyVvm.registerAll(context)
            com.shomer.phone.vvm.MailboxSync.requestAll(context)
        }
    }
}
