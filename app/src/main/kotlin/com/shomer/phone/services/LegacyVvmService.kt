package com.shomer.phone.services

import android.telecom.PhoneAccountHandle
import android.telephony.VisualVoicemailService
import android.telephony.VisualVoicemailSms
import com.shomer.phone.helpers.LegacyVvm

/** Only Android telephony can bind (BIND_VISUAL_VOICEMAIL_SERVICE on the manifest service). */
class LegacyVvmService : VisualVoicemailService() {
    override fun onCellServiceConnected(task: VisualVoicemailTask, phoneAccountHandle: PhoneAccountHandle) {
        try {
            LegacyVvm.register(this, phoneAccountHandle)
            com.shomer.phone.vvm.MailboxSync.serviceConnected(this, phoneAccountHandle)
        } finally { task.finish() }
    }
    override fun onSmsReceived(task: VisualVoicemailTask, sms: VisualVoicemailSms) {
        try {
            LegacyVvm.receive(this, sms)
            runCatching { com.shomer.phone.vvm.MailboxEnrollment.acceptStatus(this, sms) }
            if (sms.prefix == "STATUS") com.shomer.phone.vvm.MailboxSync.changed()
        } finally { task.finish() }
    }
    override fun onSimRemoved(task: VisualVoicemailTask, phoneAccountHandle: PhoneAccountHandle) {
        try {
            runCatching { com.shomer.phone.vvm.MailboxEnrollment.forget(this, phoneAccountHandle) }
            LegacyVvm.remove(this, phoneAccountHandle)
        } finally { task.finish() }
    }
    override fun onStopped(task: VisualVoicemailTask) { task.finish() }
}
