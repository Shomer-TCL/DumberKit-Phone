package com.shomer.phone.dialogs

import android.Manifest
import android.content.pm.PackageManager
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import androidx.appcompat.app.AlertDialog
import com.shomer.phone.R
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.helpers.applyOwnedKeypadWindow
import com.shomer.phone.vvm.MailboxEnrollment
import com.shomer.phone.vvm.MailboxProvider
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.helpers.PERMISSION_SEND_SMS
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics as Diag
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics.Event
import org.fossify.commons.models.RadioItem

internal interface MailboxSetupAccess {
    fun accounts(): List<PhoneAccountHandle>
    fun label(account: PhoneAccountHandle): String?
    fun status(account: PhoneAccountHandle): MailboxEnrollment.Status
    fun host(account: PhoneAccountHandle): String?
    fun approved(account: PhoneAccountHandle): Boolean
    fun ensureSmsPermission(result: (Boolean) -> Unit) = result(true)
    fun request(account: PhoneAccountHandle): Boolean
    fun approve(account: PhoneAccountHandle, host: String): Boolean
    fun refresh(account: PhoneAccountHandle)
    fun forget(account: PhoneAccountHandle)
}

private class LiveMailboxSetupAccess(private val activity: SimpleActivity) : MailboxSetupAccess {
    override fun accounts() = MailboxEnrollment.eligibleAccounts(activity)
    override fun label(account: PhoneAccountHandle) = runCatching {
        activity.getSystemService(TelecomManager::class.java)?.getPhoneAccount(account)?.label?.toString()
    }.getOrNull()
    override fun status(account: PhoneAccountHandle) = MailboxEnrollment.status(activity, account)
    override fun host(account: PhoneAccountHandle) = MailboxEnrollment.hostToReview(activity, account)
    override fun approved(account: PhoneAccountHandle) = MailboxEnrollment.approved(activity, account) != null
    override fun ensureSmsPermission(result: (Boolean) -> Unit) {
        if (activity.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) { result(true); return }
        activity.handlePermission(PERMISSION_SEND_SMS) { granted ->
            val allowed = granted && activity.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
            Diag.record(activity, if (allowed) Event.MAILBOX_SMS_PERMISSION_GRANTED else Event.MAILBOX_SMS_PERMISSION_DENIED)
            if (!activity.isFinishing && !activity.isDestroyed) result(allowed)
        }
    }
    override fun request(account: PhoneAccountHandle) = MailboxEnrollment.requestStatus(activity, account)
    override fun approve(account: PhoneAccountHandle, host: String) = MailboxEnrollment.approveHost(activity, account, host)
    override fun refresh(account: PhoneAccountHandle) { MailboxProvider.refresh(activity.applicationContext, account) }
    override fun forget(account: PhoneAccountHandle) { MailboxEnrollment.forget(activity, account) }
}

/** Only explicit keypad choices initiate status or network operations. The debug fixture uses
 * a separate in-memory implementation from its source set; production entry always uses Live. */
internal class MailboxSetupDialog(private val activity: SimpleActivity,
    private val access: MailboxSetupAccess = LiveMailboxSetupAccess(activity),
    private val done: () -> Unit) {
    fun open() {
        val accounts = access.accounts()
        if (accounts.isEmpty()) { activity.toast(R.string.vvm_mailbox_status_failed); done(); return }
        val labels = accounts.mapIndexed { i, account ->
            val label = access.label(account)
            RadioItem(i, label?.takeIf { it.isNotBlank() } ?: activity.getString(R.string.vvm_mailbox_account, i + 1))
        }
        DpadRadioGroupDialog(activity, ArrayList(labels), -1, R.string.vvm_mailbox_setup, cancelCallback = done) {
            accounts.getOrNull(it as Int)?.let(::options)
        }
    }

    private fun options(account: PhoneAccountHandle) {
        if (account !in access.accounts()) { done(); return }
        val candidate = access.host(account)
        val approved = access.approved(account)
        val items = arrayListOf<RadioItem>()
        val status = access.status(account)
        if (candidate == null) {
            val hint = when (status) {
                MailboxEnrollment.Status.WAITING -> R.string.vvm_mailbox_waiting
                MailboxEnrollment.Status.NO_RESPONSE -> R.string.vvm_mailbox_no_response
                MailboxEnrollment.Status.SEND_FAILED -> R.string.vvm_mailbox_send_failed
                MailboxEnrollment.Status.NEEDS_SETUP -> R.string.vvm_mailbox_needs_setup
                MailboxEnrollment.Status.UNVERIFIED_SERVER -> R.string.vvm_mailbox_unverified
                MailboxEnrollment.Status.INVALID_RESPONSE -> R.string.vvm_mailbox_invalid
                MailboxEnrollment.Status.ACCOUNT_UNVERIFIED -> R.string.vvm_mailbox_unverified_account
                else -> R.string.vvm_mailbox_status
            }
            items.add(RadioItem(0, activity.getString(hint)))
        }
        if (candidate != null && !approved) items.add(RadioItem(1, activity.getString(R.string.vvm_mailbox_review)))
        if (approved) items.add(RadioItem(2, activity.getString(R.string.vvm_mailbox_refresh)))
        items.add(RadioItem(3, activity.getString(R.string.vvm_mailbox_forget)))
        DpadRadioGroupDialog(activity, items, -1, R.string.vvm_mailbox_setup, cancelCallback = done) { picked ->
            when (picked as Int) {
                0 -> if (status == MailboxEnrollment.Status.WAITING) {
                    activity.toast(R.string.vvm_mailbox_waiting); done()
                } else confirm(activity.getString(R.string.vvm_mailbox_status_confirm)) {
                    access.ensureSmsPermission { allowed ->
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            activity.toast(if (!allowed) R.string.vvm_mailbox_permission_denied else if (access.request(account))
                                R.string.vvm_mailbox_status_sent else R.string.vvm_mailbox_status_failed)
                            done()
                        }
                    }
                }
                1 -> if (candidate != null) confirm(activity.getString(R.string.vvm_mailbox_review_confirm, candidate)) {
                    if (!access.approve(account, candidate)) activity.toast(R.string.vvm_mailbox_status_failed)
                    done()
                }
                2 -> ensureBackgroundThread {
                    val result = runCatching { access.refresh(account) }
                    activity.runOnUiThread {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            activity.toast(if (result.isSuccess) R.string.vvm_mailbox_refresh_ok else R.string.vvm_mailbox_refresh_failed)
                            done()
                        }
                    }
                }
                3 -> confirm(activity.getString(R.string.vvm_mailbox_forget_confirm)) {
                    access.forget(account); done()
                }
            }
        }
    }

    private fun confirm(message: String, action: () -> Unit) {
        val d = AlertDialog.Builder(activity).setTitle(R.string.vvm_mailbox_setup).setMessage(message)
            .setNegativeButton(org.fossify.commons.R.string.cancel) { _, _ -> done() }
            .setPositiveButton(R.string.vvm_mailbox_connect) { _, _ -> action() }
            .setOnCancelListener { done() }.show()
        d.applyOwnedKeypadWindow(activity)
        d.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
    }
}
