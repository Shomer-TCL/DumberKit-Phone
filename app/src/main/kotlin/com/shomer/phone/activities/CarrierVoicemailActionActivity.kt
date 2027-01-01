package com.shomer.phone.activities

import android.app.Activity
import android.app.PendingIntent
import android.os.Bundle
import android.telecom.PhoneAccountHandle
import android.widget.Toast
import com.shomer.phone.R
import com.shomer.phone.helpers.CarrierVoicemailNotifier as Notice
import com.shomer.phone.helpers.VisualVoicemail

/** A real user tap of the current private notification; recheck the SIM and role before doing anything. */
class CarrierVoicemailActionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            val ok = runCatching {
                val account = intent.getParcelableExtra<PhoneAccountHandle>(Notice.EXTRA_ACCOUNT)
                    ?: return@runCatching false
                if (!Notice.isDefault(this) || !Notice.isKnownSim(this, account, true) ||
                    !Notice.isCurrent(this, account, intent.getStringExtra(Notice.EXTRA_TOKEN))) return@runCatching false
                if (com.shomer.phone.vvm.MailboxEnrollment.approvedSession(this, account) != null) {
                    VisualVoicemailActivity.open(this, account)
                    return@runCatching true
                }
                val systemAction = Notice.trustedAction(this,
                    intent.getParcelableExtra<PendingIntent>(Notice.EXTRA_SYSTEM_ACTION))
                if (systemAction != null) {
                    systemAction.send()
                    true
                } else if (!intent.getBooleanExtra(Notice.EXTRA_SETTINGS, false)) {
                    VisualVoicemail.callVoicemail(this, account)
                } else false
            }.getOrDefault(false)
            if (!ok) Toast.makeText(this, R.string.port_voicemail_failed, Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
