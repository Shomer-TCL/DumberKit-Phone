package com.shomer.phone.helpers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.provider.Settings
import android.telecom.Call
import androidx.core.content.ContextCompat

/**
 * For phones that tell apps nothing about the flip (no hinge or hall sensor, no "keys hidden" change): during a call
 * the display going off is read as the flip closing, and the display coming back on while it rings, after it was
 * off, as the flip opening. These are presentation hints only; CallService never acts on them as call controls.
 *
 * Display changes that are not the flip are left out: the call screen turning the display off itself, the display
 * going dark at the ear (proximity), and Android's own screen timeout (nothing pressed for that long). A press of the
 * power key can't be told apart from closing the flip.
 */
class FlipScreenFallback(private val context: Context, private val onFlip: (open: Boolean) -> Unit) {
    companion object {
        private const val APP_SCREEN_OFF_GRACE_MS = 3_000L
        private const val RING_START_GRACE_MS = 2_000L
        private const val TIMEOUT_MARGIN_MS = 2_000L

        @Volatile
        private var appScreenOffAt = 0L

        @Volatile
        var proximityHeld = false

        @Volatile
        private var lastUserActivityAt = 0L

        /** The call screen is about to turn the display off itself. */
        fun markAppScreenOff() {
            appScreenOffAt = SystemClock.elapsedRealtime()
        }

        /** A key was pressed on the call screen (for telling the screen timeout apart). */
        fun markUserActivity() {
            lastUserActivityAt = SystemClock.elapsedRealtime()
        }

        /**
         * The display just went off for a reason that is neither the flip nor the power key: the call screen turned
         * it off itself, the phone is at the ear, or Android's screen timeout ran out.
         */
        fun screenOffByOther(context: Context): Boolean {
            val now = SystemClock.elapsedRealtime()
            return now - appScreenOffAt < APP_SCREEN_OFF_GRACE_MS ||
                proximityHeld ||
                now - lastUserActivityAt >= screenTimeoutMs(context) - TIMEOUT_MARGIN_MS
        }

        private fun screenTimeoutMs(context: Context): Long = try {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT).toLong()
        } catch (e: Exception) {
            30_000L
        }
    }

    private var registered = false
    private var ringingSince = 0L
    private var offWhileRinging = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> screenOff()
                Intent.ACTION_SCREEN_ON -> screenOn()
            }
        }
    }

    fun start() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        try {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
        } catch (e: Exception) {
        }
        markUserActivity()
    }

    fun stop() {
        if (registered) {
            try {
                context.unregisterReceiver(receiver)
            } catch (e: Exception) {
            }
        }
        registered = false
        ringingSince = 0L
        offWhileRinging = false
    }

    private fun screenOff() {
        val now = SystemClock.elapsedRealtime()
        if (CallManager.getState() == Call.STATE_RINGING) {
            if (ringingSince == 0L) ringingSince = now
            offWhileRinging = true
            return
        }

        if (CallManager.getPhoneState() == NoCall) return
        if (screenOffByOther(context)) return
        onFlip(false)
    }

    private fun screenOn() {
        markUserActivity()
        if (CallManager.getState() != Call.STATE_RINGING) {
            ringingSince = 0L
            offWhileRinging = false
            return
        }

        val now = SystemClock.elapsedRealtime()
        if (ringingSince == 0L) {
            // the ringing call itself woke the display
            ringingSince = now
            return
        }

        if (offWhileRinging && now - ringingSince >= RING_START_GRACE_MS) {
            offWhileRinging = false
            onFlip(true)
        }
    }
}
