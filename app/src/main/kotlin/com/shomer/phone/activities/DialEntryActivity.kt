package com.shomer.phone.activities

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import com.shomer.phone.R
import com.shomer.phone.extensions.parseTelPrefill
import com.shomer.phone.helpers.CallManager
import com.shomer.phone.helpers.NoCall
import com.shomer.phone.helpers.PhoneTaskScreens
import org.fossify.commons.extensions.toast

/**
 * Public implicit DIAL/VIEW activity. The system chooses the original task before we forward.
 * Reorder an existing record within that task (including one whose process died) without clearing
 * the caller's stack or opening a different task. Never forward externally supplied extras or flags.
 */
class DialEntryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            if (savedInstanceState != null) return
            val incoming = intent ?: return
            if (incoming.action != Intent.ACTION_DIAL && incoming.action != Intent.ACTION_VIEW) return
            val parsed = parseTelPrefill(incoming.data)
            if ((incoming.action == Intent.ACTION_VIEW || incoming.data != null) && parsed == null) {
                toast(R.string.port_invalid_dial_number)
            }
            // Reconstruct only the validated passive number. Invalid data is an empty preview, never
            // a call request. A blank entry starts with an empty keypad.
            val preview = Intent(Intent.ACTION_DIAL, parsed?.let { Uri.fromParts("tel", it.dial, null) })
                .setClass(this, DialpadActivity::class.java)
            // During a call the transient add-call keypad is a distinct session. Do not reorder it.
            if (canReorderDialpad(this)) {
                preview.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                PhoneTaskScreens.offerStandalone(this, incoming)?.let {
                    preview.putExtra(PhoneTaskScreens.EXTRA_STANDALONE_DIAL, it)
                }
            }
            startActivity(preview)
        } finally {
            finish()
        }
    }
}

/** Only reorder ordinary keypad records while Telecom is verifiably idle. */
internal fun canReorderDialpad(context: Context): Boolean =
    CallManager.getPhoneState() == NoCall && runCatching {
        context.getSystemService(TelecomManager::class.java)?.isInCall == false
    }.getOrDefault(false)
