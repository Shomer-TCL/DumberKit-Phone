package com.shomer.phone.testing

import android.content.ComponentName
import android.os.Build
import android.os.Bundle
import android.telecom.PhoneAccountHandle
import android.widget.TextView
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.dialogs.MailboxSetupAccess
import com.shomer.phone.dialogs.MailboxSetupDialog
import com.shomer.phone.vvm.MailboxEnrollment

/** Disposable API30 emulator-only UI fixture. Uses real keypad dialogs with pure fake access.
 * No Telecom/SMS/network methods, no saved credentials, no exported production entry. */
class MailboxSetupFixtureActivity : SimpleActivity() {
    private var requests = 0
    private var approvals = 0
    private var refreshes = 0
    private var forgets = 0
    private lateinit var result: TextView
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(packageName.endsWith(".debug") && Build.VERSION.SDK_INT == 30 &&
            (Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish" || Build.FINGERPRINT.contains("generic")))
        result = TextView(this).apply {
            text = "Synthetic mailbox test"; isFocusable = true
        }
        setContentView(result)
        val mode = intent.getStringExtra("mode")
        check(mode in setOf("status", "review", "approved", "waiting", "disabled", "denied"))
        val account = PhoneAccountHandle(ComponentName("com.android.phone",
            "com.android.services.telephony.TelephonyConnectionService"), "fixture-only")
        val access = object : MailboxSetupAccess {
            private fun exact(a: PhoneAccountHandle) { check(a == account) }
            override fun accounts() = if (mode == "disabled") emptyList() else listOf(account)
            override fun label(account: PhoneAccountHandle) = "Synthetic SIM".also { exact(account) }
            override fun status(account: PhoneAccountHandle) = when (mode) {
                "review" -> MailboxEnrollment.Status.REVIEW_HOST
                "approved" -> MailboxEnrollment.Status.APPROVED
                "waiting" -> MailboxEnrollment.Status.WAITING
                else -> MailboxEnrollment.Status.NONE
            }.also { exact(account) }
            override fun host(account: PhoneAccountHandle) = if (mode in setOf("review", "approved")) "fixture.imsvm.com" else null
            override fun approved(account: PhoneAccountHandle) = (mode == "approved").also { exact(account) }
            override fun ensureSmsPermission(result: (Boolean) -> Unit) = result(mode != "denied")
            override fun request(account: PhoneAccountHandle): Boolean { exact(account); requests++; return true }
            override fun approve(account: PhoneAccountHandle, host: String): Boolean {
                exact(account); check(host == "fixture.imsvm.com"); approvals++; return true
            }
            override fun refresh(account: PhoneAccountHandle) { exact(account); check(mode == "approved"); refreshes++ }
            override fun forget(account: PhoneAccountHandle) { exact(account); forgets++ }
        }
        result.post {
            MailboxSetupDialog(this, access) {
                result.text = "Fixture requests=$requests approvals=$approvals refreshes=$refreshes forgets=$forgets"
            }.open()
        }
    }
}
