package com.shomer.phone.dialogs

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
import org.fossify.commons.models.RadioItem

/** Only explicit keypad choices initiate status or network operations. */
internal class MailboxSetupDialog(private val activity: SimpleActivity, private val done: () -> Unit) {
    fun open() {
        val accounts = MailboxEnrollment.eligibleAccounts(activity)
        if (accounts.isEmpty()) { activity.toast(R.string.vvm_mailbox_status_failed); done(); return }
        val telecom = activity.getSystemService(TelecomManager::class.java)
        val labels = accounts.mapIndexed { i, account ->
            val label = runCatching { telecom?.getPhoneAccount(account)?.label?.toString() }.getOrNull()
            RadioItem(i, label?.takeIf { it.isNotBlank() } ?: activity.getString(R.string.vvm_mailbox_account, i + 1))
        }
        DpadRadioGroupDialog(activity, ArrayList(labels), -1, R.string.vvm_mailbox_setup, cancelCallback = done) {
            accounts.getOrNull(it as Int)?.let(::options)
        }
    }

    private fun options(account: PhoneAccountHandle) {
        if (account !in MailboxEnrollment.eligibleAccounts(activity)) { done(); return }
        val candidate = MailboxEnrollment.hostToReview(activity, account)
        val approved = MailboxEnrollment.approved(activity, account) != null
        val items = arrayListOf<RadioItem>()
        val status = MailboxEnrollment.status(activity, account)
        if (candidate == null) {
            val hint = when (status) {
                MailboxEnrollment.Status.WAITING -> R.string.vvm_mailbox_waiting
                MailboxEnrollment.Status.NO_RESPONSE -> R.string.vvm_mailbox_no_response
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
                    activity.toast(if (MailboxEnrollment.requestStatus(activity, account))
                        R.string.vvm_mailbox_status_sent else R.string.vvm_mailbox_status_failed)
                    done()
                }
                1 -> if (candidate != null) confirm(activity.getString(R.string.vvm_mailbox_review_confirm, candidate)) {
                    if (!MailboxEnrollment.approveHost(activity, account, candidate)) activity.toast(R.string.vvm_mailbox_status_failed)
                    done()
                }
                2 -> ensureBackgroundThread {
                    val result = runCatching { MailboxProvider.refresh(activity.applicationContext, account) }
                    activity.runOnUiThread {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            activity.toast(if (result.isSuccess) R.string.vvm_mailbox_refresh_ok else R.string.vvm_mailbox_refresh_failed)
                            done()
                        }
                    }
                }
                3 -> confirm(activity.getString(R.string.vvm_mailbox_forget_confirm)) {
                    MailboxEnrollment.forget(activity, account); done()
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
