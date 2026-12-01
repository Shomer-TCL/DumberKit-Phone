package org.fossify.phone.activities

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import org.fossify.phone.helpers.CallBackLater

/** Runs a button of the "call back" reminder and closes; it shows nothing itself. */
class CallBackActionActivity : SimpleActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val helper = CallBackLater(this)
        val entry = helper.getEntry(intent.getLongExtra(CallBackLater.EXTRA_ID, 0L))
        if (entry != null) {
            helper.remove(entry.id)
            if (intent.action == CallBackLater.ACTION_CALL) {
                try {
                    startActivity(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", entry.number, null)).setClass(this, DialerActivity::class.java))
                } catch (ignored: Exception) {
                }
            }
        }
        finish()
    }
}
