package com.shomer.phone.activities

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.shomer.phone.helpers.CallManager
import com.shomer.phone.helpers.EXTRA_OPEN_CALL_HISTORY
import com.shomer.phone.helpers.NoCall
import org.fossify.commons.extensions.telecomManager

/**
 * The green Call key outside the phone app (android.intent.action.CALL_BUTTON, also sent by the Shomer launcher's
 * Home screen): during a call it brings the call screen back, otherwise it opens the call history. It has no
 * screen of its own. A ringing call is answered by Android itself and never gets here. The dial pad's own green
 * key (dial the typed number) is not this.
 */
class CallButtonActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            open()
        }
        finish()
    }

    @SuppressLint("MissingPermission")
    private fun open() {
        val inCall = runCatching { telecomManager.isInCall }.getOrDefault(false) || CallManager.getPhoneState() != NoCall
        if (inCall) {
            val shown = runCatching { telecomManager.showInCallScreen(false) }.isSuccess
            // the call service may not hold the call (yet): this screen is in front, so it may open the call screen
            if (!shown || CallManager.getPhoneState() != NoCall) {
                runCatching { startActivity(CallActivity.getStartIntent(this)) }
            }
            return
        }

        runCatching {
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_OPEN_CALL_HISTORY, true)
            })
        }
    }
}
