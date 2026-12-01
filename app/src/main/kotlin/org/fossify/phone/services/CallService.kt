package org.fossify.phone.services

import android.content.res.Configuration
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import org.fossify.commons.extensions.canUseFullScreenIntent
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.helpers.PERMISSION_POST_NOTIFICATIONS
import org.fossify.phone.activities.CallActivity
import org.fossify.phone.extensions.config
import org.fossify.phone.extensions.isOutgoing
import org.fossify.phone.extensions.keyguardManager
import org.fossify.phone.extensions.powerManager
import org.fossify.phone.helpers.CallManager
import org.fossify.phone.helpers.CallNotificationManager
import org.fossify.phone.helpers.CallRecorder
import org.fossify.phone.helpers.FLIP_CLOSE_END_ALWAYS
import org.fossify.phone.helpers.FLIP_CLOSE_END_NOT_SPEAKER
import org.fossify.phone.helpers.FlipWatcher
import org.fossify.phone.helpers.OuterCallScreen
import org.fossify.phone.helpers.PowerKeyHangup
import org.fossify.phone.helpers.getCallContact
import org.fossify.phone.models.AudioRoute
import org.fossify.phone.helpers.NoCall
import org.fossify.phone.models.Events
import org.greenrobot.eventbus.EventBus

class CallService : InCallService() {
    private val callNotificationManager by lazy { CallNotificationManager(this) }
    private var flipWatcher: FlipWatcher? = null
    private var powerKeyHangup: PowerKeyHangup? = null

    private val callListener = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            super.onStateChanged(call, state)
            if (state != Call.STATE_RINGING) {
                OuterCallScreen.hide()
            }
            if (state == Call.STATE_DISCONNECTED || state == Call.STATE_DISCONNECTING) {
                callNotificationManager.cancelNotification()
            } else {
                callNotificationManager.setupNotification()
            }
        }
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        CallManager.onCallAdded(call)
        CallManager.inCallService = this
        call.registerCallback(callListener)
        startFlipWatcher()

        if (!call.isOutgoing() && call.state == Call.STATE_RINGING) {
            getCallContact(applicationContext, call) { contact ->
                if (call.state == Call.STATE_RINGING) {
                    OuterCallScreen.show(this, contact.name, contact.number)
                }
            }
        }

        // Incoming/Outgoing (locked): high priority (FSI)
        // Incoming (unlocked): if user opted in, low priority ➜ manual activity start, otherwise high priority (FSI)
        // Outgoing (unlocked): low priority ➜ manual activity start
        val isIncoming = !call.isOutgoing()
        val isDeviceLocked = !powerManager.isInteractive || keyguardManager.isDeviceLocked
        val lowPriority = when {
            isIncoming && isDeviceLocked -> false
            !isIncoming && isDeviceLocked -> false
            isIncoming && !isDeviceLocked -> config.alwaysShowFullscreen
            else -> true
        }

        callNotificationManager.setupNotification(lowPriority)
        if (
            lowPriority
            || !hasPermission(PERMISSION_POST_NOTIFICATIONS)
            || !canUseFullScreenIntent()
        ) {
            try {
                startActivity(CallActivity.getStartIntent(this))
            } catch (_: Exception) {
                // seems like startActivity can throw AndroidRuntimeException and
                // ActivityNotFoundException, not yet sure when and why, lets show a notification
                callNotificationManager.setupNotification()
            }
        }
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        call.unregisterCallback(callListener)
        val wasPrimaryCall = call == CallManager.getPrimaryCall()
        CallManager.onCallRemoved(call)
        if (CallManager.getPhoneState() == NoCall) {
            CallManager.inCallService = null
            callNotificationManager.cancelNotification()
            stopFlipWatcher()
            OuterCallScreen.hide()
            CallRecorder.stop(this)
        } else {
            callNotificationManager.setupNotification()
            if (wasPrimaryCall) {
                startActivity(CallActivity.getStartIntent(this))
            }
        }

        EventBus.getDefault().post(Events.RefreshCallLog)
    }

    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        super.onCallAudioStateChanged(audioState)
        if (audioState != null) {
            CallManager.onAudioStateChanged(audioState)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        flipWatcher?.onConfigurationChanged(newConfig)
    }

    override fun onDestroy() {
        super.onDestroy()
        callNotificationManager.cancelNotification()
        stopFlipWatcher()
        OuterCallScreen.hide()
    }

    // ---- flip ----

    private fun startFlipWatcher() {
        if (flipWatcher == null) {
            flipWatcher = FlipWatcher(this) { open -> onFlip(open) }.also { it.start() }
        }
        if (powerKeyHangup == null) {
            powerKeyHangup = PowerKeyHangup(this).also { it.start() }
        }
    }

    private fun stopFlipWatcher() {
        flipWatcher?.stop()
        flipWatcher = null
        powerKeyHangup?.stop()
        powerKeyHangup = null
    }

    /**
     * Opening the flip answers a ringing call (Settings, Open flip to answer). Closing it ends a call in progress:
     * always, or only when the speaker is off (Settings, Close flip to end). Closing it while it rings does nothing.
     */
    private fun onFlip(open: Boolean) {
        val state = CallManager.getState()
        if (open) {
            if (state == Call.STATE_RINGING && config.flipOpenAnswer) {
                CallManager.accept()
            }
            return
        }

        if (state == Call.STATE_RINGING || CallManager.getPhoneState() == NoCall) {
            return
        }
        val end = when (config.flipCloseEnd) {
            FLIP_CLOSE_END_ALWAYS -> true
            FLIP_CLOSE_END_NOT_SPEAKER -> CallManager.getCallAudioRoute() != AudioRoute.SPEAKER
            else -> false
        }
        if (end) {
            CallManager.reject()
        }
    }
}
