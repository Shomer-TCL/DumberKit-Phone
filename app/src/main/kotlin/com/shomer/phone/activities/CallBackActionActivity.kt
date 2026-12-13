package com.shomer.phone.activities

import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import com.shomer.phone.R
import com.shomer.phone.extensions.startCallIntent
import com.shomer.phone.helpers.CallBackIdentity
import com.shomer.phone.helpers.CallBackLater
import com.shomer.phone.helpers.applyOwnedKeypadWindow
import org.fossify.commons.extensions.toast

/** Explicit private shade action. Opening a card never places a call or removes a reminder. */
class CallBackActionActivity : SimpleActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val action = intent.action
        val id = intent.getLongExtra(CallBackLater.EXTRA_ID, 0L)
        if (id == 0L || action !in setOf(CallBackLater.ACTION_OPEN, CallBackLater.ACTION_CALL, CallBackLater.ACTION_DONE) ||
            intent.data != CallBackIdentity.uri(action.orEmpty(), id)) {
            finish()
            return
        }
        val helper = CallBackLater(this)
        val entry = helper.getEntry(id)
        if (entry == null) {
            toast(R.string.phone_callback_unavailable)
            finish()
            return
        }
        if (action == CallBackLater.ACTION_DONE) {
            if (!helper.remove(id)) toast(R.string.phone_callback_unavailable)
            finish()
            return
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.port_call_back_later)
            .setMessage(listOf(entry.name, entry.number, entry.note).filter { it.isNotBlank() }.distinct().joinToString("\n"))
            .setNegativeButton(org.fossify.commons.R.string.cancel) { _, _ -> finish() }
            .setNeutralButton(R.string.port_done) { _, _ ->
                if (!helper.remove(id)) toast(R.string.phone_callback_unavailable)
                finish()
            }
            .setPositiveButton(R.string.port_call_now, null)
            .setOnCancelListener { finish() }
            .show()
        dialog.applyOwnedKeypadWindow(this)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (helper.getEntry(id) != entry) {
                toast(R.string.phone_callback_unavailable)
                dialog.dismiss()
                finish()
            } else {
                startCallIntent(entry.number) {
                    dialog.dismiss()
                    finish()
                }
                // Keep the reminder until explicit Done. A chooser/call can fail or be canceled.
            }
        }
    }
}
