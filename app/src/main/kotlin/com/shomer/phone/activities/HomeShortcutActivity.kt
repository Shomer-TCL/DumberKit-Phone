package com.shomer.phone.activities

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import com.shomer.phone.helpers.HomeHoldHandoff
import com.shomer.phone.helpers.PhoneTaskScreens
import com.shomer.phone.helpers.toggleRingerVibrate

/**
 * The launcher's Home screen holds, done as in the dial pad (guarded by the CALL_SETTINGS permission, so only
 * Shomer's own signed or privileged apps can send them):
 * - [ACTION_SPEED_DIAL] with [EXTRA_DIGIT] 1-9: the dial pad opens with the digit typed and does what holding it
 *   alone does there (1 voicemail, 2-9 the speed dial saved on it, with its confirmation and SIM choice; an empty
 *   slot asks "Speed dial N is empty. Set it now?");
 * - [ACTION_TOGGLE_VIBRATE]: ring / vibrate, with the dial pad's toast.
 */
class HomeShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            when (intent?.action) {
                ACTION_SPEED_DIAL -> {
                    val token = HomeHoldHandoff.shared.offer(intent.getIntExtra(EXTRA_DIGIT, -1), SystemClock.uptimeMillis())
                    if (token != null) {
                        runCatching {
                            startActivity(Intent(this, DialpadActivity::class.java).apply {
                                putExtra(HomeHoldHandoff.EXTRA_TOKEN, token)
                                if (canReorderDialpad(this@HomeShortcutActivity)) {
                                    addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                                    PhoneTaskScreens.offerStandalone(this@HomeShortcutActivity, this@HomeShortcutActivity.intent)?.let {
                                        putExtra(PhoneTaskScreens.EXTRA_STANDALONE_DIAL, it)
                                    }
                                }
                            })
                        }
                    }
                }

                ACTION_TOGGLE_VIBRATE -> toggleRingerVibrate()
            }
        }
        finish()
    }

    companion object {
        const val ACTION_SPEED_DIAL = "com.shomer.phone.action.SPEED_DIAL"
        const val ACTION_TOGGLE_VIBRATE = "com.shomer.phone.action.TOGGLE_VIBRATE"
        const val EXTRA_DIGIT = "com.shomer.phone.extra.DIGIT"
    }
}
