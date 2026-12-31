package com.shomer.phone.receivers

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telecom.PhoneAccountHandle
import android.telephony.TelephonyManager
import com.shomer.phone.helpers.CarrierVoicemailNotifier as Notice
import com.shomer.phone.helpers.CarrierVoicemailPolicy

/** Android protects this broadcast; the manifest further requires MODIFY_PHONE_STATE of its sender. */
class CarrierVoicemailReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_SHOW_VOICEMAIL_NOTIFICATION) return
        if (!Notice.isDefault(context)) {
            runCatching { Notice.cancelOwn(context) }
            return
        }
        runCatching {
            // The genuine carrier broadcast includes the exact PSTN account, never guess a number or SIM.
            val account = intent.getParcelableExtra<PhoneAccountHandle>(TelephonyManager.EXTRA_PHONE_ACCOUNT_HANDLE)
                ?: return
            if (!Notice.isOwnSimIdentity(account)) return
            val count = CarrierVoicemailPolicy.displayCount(
                if (intent.hasExtra(TelephonyManager.EXTRA_NOTIFICATION_COUNT))
                    intent.getIntExtra(TelephonyManager.EXTRA_NOTIFICATION_COUNT, -1) else null)
            // A real zero still clears this exact former SIM after deactivation/removal.
            if (count != 0 && !Notice.isKnownSim(context, account)) return
            val call = Notice.trustedAction(context,
                intent.getParcelableExtra<PendingIntent>(TelephonyManager.EXTRA_CALL_VOICEMAIL_INTENT))
            val settings = Notice.trustedAction(context,
                intent.getParcelableExtra<PendingIntent>(TelephonyManager.EXTRA_LAUNCH_VOICEMAIL_SETTINGS_INTENT))
            Notice.publish(context, account, count, intent.getBooleanExtra(TelephonyManager.EXTRA_IS_REFRESH, false),
                count != 0 && Notice.persistent(context, account),
                call ?: settings, call == null && intent.hasExtra(TelephonyManager.EXTRA_LAUNCH_VOICEMAIL_SETTINGS_INTENT))
        }
    }
}
