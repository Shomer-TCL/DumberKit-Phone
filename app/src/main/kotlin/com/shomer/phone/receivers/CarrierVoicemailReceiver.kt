package com.shomer.phone.receivers

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telecom.PhoneAccountHandle
import android.telephony.TelephonyManager
import com.shomer.phone.helpers.CarrierVoicemailNotifier as Notice
import com.shomer.phone.helpers.CarrierVoicemailPolicy
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics as Diag
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics.Event

/** Android protects this broadcast; the manifest further requires MODIFY_PHONE_STATE of its sender. */
class CarrierVoicemailReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_SHOW_VOICEMAIL_NOTIFICATION) return
        fun record(event: Event) = Diag.record(context, event)
        record(Event.RECEIVER_ARRIVED)
        if (!Diag.hasPhonePermission(context)) record(Event.READ_PHONE_STATE_MISSING)
        if (!Notice.isDefault(context)) {
            if (Diag.roleHeld(context) != true) record(Event.ROLE_REJECTED)
            if (Diag.telecomDefault(context) != true) record(Event.TELECOM_DEFAULT_REJECTED)
            runCatching { com.shomer.phone.helpers.LegacyVvm.clear(context) }.onFailure { record(Event.RECEIVER_ERROR) }
            return
        }
        runCatching {
            val account = intent.getParcelableExtra<PhoneAccountHandle>(TelephonyManager.EXTRA_PHONE_ACCOUNT_HANDLE)
            if (account == null) { record(Event.ACCOUNT_MISSING); return }
            Notice.identityRejection(account)?.let { record(it); return }
            val supplied = if (intent.hasExtra(TelephonyManager.EXTRA_NOTIFICATION_COUNT))
                intent.getIntExtra(TelephonyManager.EXTRA_NOTIFICATION_COUNT, -1) else null
            val count = CarrierVoicemailPolicy.displayCount(supplied)
            record(when {
                supplied != null && supplied >= 255 -> Event.COUNT_OVERFLOW
                count == 0 -> Event.COUNT_ZERO
                count == -1 -> Event.COUNT_UNKNOWN
                count > 0 -> Event.COUNT_POSITIVE
                else -> Event.COUNT_INVALID
            })
            // A real zero still clears this exact former SIM after deactivation/removal.
            if (count != 0) Notice.knownSimRejection(context, account)?.let { record(it); return }
            record(Event.ACCOUNT_VALID)
            val refresh = intent.getBooleanExtra(TelephonyManager.EXTRA_IS_REFRESH, false)
            if (refresh) record(Event.REFRESH)
            val call = Notice.trustedAction(context, intent.getParcelableExtra<PendingIntent>(TelephonyManager.EXTRA_CALL_VOICEMAIL_INTENT))
            val settings = Notice.trustedAction(context, intent.getParcelableExtra<PendingIntent>(TelephonyManager.EXTRA_LAUNCH_VOICEMAIL_SETTINGS_INTENT))
            record(if (call != null || settings != null) Event.TRUSTED_ACTION else Event.NO_TRUSTED_ACTION)
            val persistent = count != 0 && Notice.persistent(context, account)
            if (persistent) record(Event.CARRIER_PERSISTENT)
            runCatching {
                // Background mailbox reconciliation and the protected MWI broadcast must
                // serialize merged count and publication; a stale MWI zero must not clear a
                // newer complete Visual Voicemail snapshot between these two operations.
                synchronized(com.shomer.phone.helpers.LegacyVvm) {
                    val effective = com.shomer.phone.helpers.LegacyVvm.effectiveMwi(context, account, count) ?: return
                    Notice.publish(context, account, effective, refresh, effective != 0 && Notice.persistent(context, account),
                        call ?: settings, call == null && intent.hasExtra(TelephonyManager.EXTRA_LAUNCH_VOICEMAIL_SETTINGS_INTENT))
                }
            }.onFailure { record(Event.PUBLISH_ERROR) }
        }.onFailure { record(Event.RECEIVER_ERROR) }
    }
}
