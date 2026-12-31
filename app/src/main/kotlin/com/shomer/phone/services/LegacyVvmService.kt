package com.shomer.phone.services

import android.telecom.PhoneAccountHandle
import android.telephony.VisualVoicemailService
import android.telephony.VisualVoicemailSms
import com.shomer.phone.helpers.LegacyVvm

/** Only Android telephony can bind (BIND_VISUAL_VOICEMAIL_SERVICE on the manifest service). */
class LegacyVvmService : VisualVoicemailService() {
    override fun onCellServiceConnected(task: VisualVoicemailTask, phoneAccountHandle: PhoneAccountHandle) {
        try { LegacyVvm.register(this, phoneAccountHandle) } finally { task.finish() }
    }
    override fun onSmsReceived(task: VisualVoicemailTask, sms: VisualVoicemailSms) {
        try { LegacyVvm.receive(this, sms) } finally { task.finish() }
    }
    override fun onSimRemoved(task: VisualVoicemailTask, phoneAccountHandle: PhoneAccountHandle) {
        try { LegacyVvm.remove(this, phoneAccountHandle) } finally { task.finish() }
    }
    override fun onStopped(task: VisualVoicemailTask) { task.finish() }
}
