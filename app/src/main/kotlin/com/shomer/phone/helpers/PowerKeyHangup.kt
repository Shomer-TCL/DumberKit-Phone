package com.shomer.phone.helpers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.telecom.Call
import androidx.core.content.ContextCompat

/**
 * On a privileged install, the power (End) key can hang up a call in progress.
 * A normal install leaves the system setting and screen-off events alone.
 *
 * Apps are never told about the power key, so two roads are taken:
 * - Android's own "Power button ends call" setting is switched on. Only a system app, or one given the
 *   WRITE_SECURE_SETTINGS permission, may change it.
 * - During a call (not while it rings), the display going off is read as the power key, unless it went off for
 *   something else: the call screen itself, the phone at the ear, the screen timeout, or the flip closing as reported
 *   by a real flip sensor. On a phone with no flip sensor the flip closing can't be told apart from the power key, so
 *   closing it hangs up too.
 */
class PowerKeyHangup(private val context: Context) {
    companion object {
        private const val INCALL_POWER_BUTTON_BEHAVIOR = "incall_power_button_behavior"
        private const val INCALL_POWER_BUTTON_BEHAVIOR_HANGUP = 2
        private const val SETTLE_MS = 500L
        private const val FLIP_CLOSE_WINDOW_MS = 2_000L

        fun trySystemSetting(context: Context) {
            if (!CallPrivileges.canWriteSecureSettings(context)) return
            try {
                val resolver = context.contentResolver
                if (Settings.Secure.getInt(resolver, INCALL_POWER_BUTTON_BEHAVIOR, 1) != INCALL_POWER_BUTTON_BEHAVIOR_HANGUP) {
                    Settings.Secure.putInt(resolver, INCALL_POWER_BUTTON_BEHAVIOR, INCALL_POWER_BUTTON_BEHAVIOR_HANGUP)
                }
            } catch (e: Exception) {
                // Some firmware still refuses this system setting.
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_OFF) return
            val offAt = SystemClock.elapsedRealtime()
            if (!inCall() || FlipScreenFallback.screenOffByOther(context)) return
            // a flip sensor may report the close a moment after the display went off
            handler.postDelayed({
                if (inCall() && FlipWatcher.lastRealCloseAt < offAt - FLIP_CLOSE_WINDOW_MS) {
                    CallManager.reject()
                }
            }, SETTLE_MS)
        }
    }

    private fun inCall() = CallManager.getPhoneState() != NoCall && CallManager.getState() != Call.STATE_RINGING

    fun start() {
        if (!CallPrivileges.canWriteSecureSettings(context)) return
        trySystemSetting(context)
        if (registered) return
        try {
            ContextCompat.registerReceiver(context, receiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
        } catch (e: Exception) {
        }
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        if (registered) {
            try {
                context.unregisterReceiver(receiver)
            } catch (e: Exception) {
            }
        }
        registered = false
    }
}
