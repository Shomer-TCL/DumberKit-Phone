package com.shomer.phone.services

import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import com.shomer.phone.activities.CallActivity
import com.shomer.phone.extensions.config
import com.shomer.phone.extensions.getStateCompat
import com.shomer.phone.extensions.isOutgoing
import com.shomer.phone.extensions.keyguardManager
import com.shomer.phone.extensions.powerManager
import com.shomer.phone.helpers.HistoryViewer
import com.shomer.phone.helpers.CallManager
import com.shomer.phone.helpers.CallCallerFingerprint
import com.shomer.phone.helpers.CallNotificationManager
import com.shomer.phone.helpers.CallRecorder
import com.shomer.phone.helpers.FlipWatcher
import com.shomer.phone.helpers.LidCallPolicy
import com.shomer.phone.helpers.NativeFlipOpenAnswer
import com.shomer.phone.helpers.OuterCallScreen
import com.shomer.phone.helpers.OUTER_SCREEN_CALLER
import com.shomer.phone.helpers.PowerKeyHangup
import com.shomer.phone.helpers.getCallContact
import com.shomer.phone.models.AudioRoute
import com.shomer.phone.models.Events
import org.greenrobot.eventbus.EventBus
import org.fossify.commons.extensions.getSharedPrefs

open class CallService : InCallService() {
    private val callNotificationManager by lazy { CallNotificationManager(this) }
    private var flipWatcher: FlipWatcher? = null

    private var surfacedCall: Call? = null
    private var attemptedOpenRinging = false
    private var attemptedOpenSetup = false
    private var attemptedOpenAnswered = false
    private var outerSurface: Triple<Call, Int, CallCallerFingerprint>? = null
    private var outerGeneration = 0L
    private val outerMain = android.os.Handler(android.os.Looper.getMainLooper())

    private val coverPreferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == OUTER_SCREEN_CALLER) refreshCallSurfaces()
    }

    override fun onCreate() {
        super.onCreate()
        getSharedPrefs().registerOnSharedPreferenceChangeListener(coverPreferenceListener)
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        // Reconcile if the stock system preference was changed while our process remained alive.
        NativeFlipOpenAnswer.syncPreference(this)
        HistoryViewer.callCameOrWent()
        CallManager.onCallAdded(this, call, ::refreshCallSurfaces)
        refreshCallSurfaces()
        startFlipWatcher()
    }

    private fun refreshCallSurfaces() {
        if (CallManager.inCallService !== this) return
        CallRecorder.onCallTopologyChanged(this)
        val primary = CallManager.getPrimaryCall()
        val state = primary.getStateCompat()
        val ringing = state == Call.STATE_RINGING
        if (primary !== surfacedCall) {
            surfacedCall = primary
            attemptedOpenRinging = false
            attemptedOpenSetup = false
            attemptedOpenAnswered = false
        }
        val deviceLocked = !powerManager.isInteractive || keyguardManager.isKeyguardLocked
        val directIncomingWhileUnlocked = ringing && !deviceLocked && config.alwaysShowFullscreen
        callNotificationManager.setupNotification(lowPriority = directIncomingWhileUnlocked)
        if (primary != null) {
            // Locked or with the screen off (the flip closed) the ringing screen is opened directly too: the
            // full-screen notification is only fired by the system UI, and the flip's own system UI isn't known to
            // do it. The call screen shows over the lock screen and turns the display on (CallActivity).
            if (ringing && !attemptedOpenRinging &&
                (directIncomingWhileUnlocked || deviceLocked || !callNotificationManager.canShowFullScreen())
            ) {
                attemptedOpenRinging = true
                openInCallScreen()
            } else if (!attemptedOpenSetup && primary.isOutgoing() &&
                state in setOf(Call.STATE_NEW, Call.STATE_CONNECTING, Call.STATE_DIALING, Call.STATE_SELECT_PHONE_ACCOUNT)
            ) {
                attemptedOpenSetup = true
                openInCallScreen()
            } else if (attemptedOpenRinging && !attemptedOpenAnswered && state == Call.STATE_ACTIVE) {
                // A ringing call was answered (by opening the flip, a key or the notification): once per call,
                // bring the call screen to the front if the start while it rang never showed it.
                attemptedOpenAnswered = true
                if (!CallActivity.isShown) openInCallScreen()
            }
        }
        updateOuterScreen()
    }

    private fun openInCallScreen(showDialpad: Boolean = false) {
        if (CallManager.inCallService !== this || !CallManager.hasActiveCall()) return
        // Telecom/default UI background start eligibility is OS-dependent. Keep the
        // notification action available even when a direct request is declined.
        runCatching { startActivity(CallActivity.getStartIntent(this, showDialpad)) }
    }

    override fun onBringToForeground(showDialpad: Boolean) {
        super.onBringToForeground(showDialpad)
        openInCallScreen(showDialpad)
    }

    override fun onCanAddCallChanged(canAddCall: Boolean) {
        super.onCanAddCallChanged(canAddCall)
        if (CallManager.inCallService === this) CallManager.onCanAddCallChanged(canAddCall)
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        HistoryViewer.callCameOrWent()
        if (!CallManager.onCallRemoved(this, call)) return
        if (!CallManager.hasActiveCall()) {
            if (!CallManager.hasAttachedCalls(this)) releaseCallBinding() else refreshCallSurfaces()
            CallRecorder.stop(this)
        } else {
            refreshCallSurfaces()
        }
        EventBus.getDefault().post(Events.RefreshCallLog)
    }

    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        super.onCallAudioStateChanged(audioState)
        if (audioState != null && CallManager.inCallService === this) {
            CallManager.onAudioStateChanged(audioState)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        flipWatcher?.onConfigurationChanged(newConfig)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        releaseCallBinding()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        getSharedPrefs().unregisterOnSharedPreferenceChangeListener(coverPreferenceListener)
        releaseCallBinding()
        super.onDestroy()
    }

    private fun releaseCallBinding() {
        ++outerGeneration
        if (CallManager.detach(this)) {
            CallRecorder.onCallTopologyChanged(this)
            callNotificationManager.cancelNotification()
            OuterCallScreen.end()
        }
        surfacedCall = null
        attemptedOpenRinging = false
        attemptedOpenSetup = false
        attemptedOpenAnswered = false
        outerSurface = null
        stopFlipWatcher()
    }

    /**
     * The call on the flip's outside screen: a ringing call as incoming, an answered (or held) one as ongoing,
     * nothing while it dials or ends. OuterCallScreen draws it only while the flip is closed.
     */
    private fun updateOuterScreen() {
        val call = CallManager.getPrimaryCall()
        val state = call.getStateCompat()
        val ongoing = state == Call.STATE_ACTIVE || state == Call.STATE_HOLDING
        if (call == null || !config.outerScreenCaller || !OuterCallScreen.hasOuterDisplay(this) ||
            !(ongoing || (state == Call.STATE_RINGING && !call.isOutgoing()))
        ) {
            ++outerGeneration
            outerSurface = null
            OuterCallScreen.hide()
            return
        }
        val next = Triple(call, state, CallCallerFingerprint.capture(call))
        if (outerSurface == next) return
        outerSurface = next
        val generation = ++outerGeneration
        outerMain.post {
            if (outerGeneration == generation && CallManager.inCallService === this) {
                // Don't leave the previous caller visible while enrichment runs.
                OuterCallScreen.show(this, "", "", ongoing)
                getCallContact(applicationContext, call) { contact ->
                    outerMain.post {
                        if (outerGeneration == generation && CallManager.inCallService === this &&
                            call === CallManager.getPrimaryCall() && call.getStateCompat() == state
                        ) OuterCallScreen.show(this, contact.name, contact.number, ongoing)
                    }
                }
            }
        }
    }

    // ---- flip ----

    private fun startFlipWatcher() {
        if (flipWatcher == null) {
            PowerKeyHangup.enableNativeWhenAllowed(this)
            flipWatcher = FlipWatcher(this, ::onFlip).also { it.start() }
        }
    }

    private fun stopFlipWatcher() {
        flipWatcher?.stop()
        flipWatcher = null
    }

    /** Only a real lid signal can answer or end a call; a display hint can update the outer screen. */
    private fun onFlip(open: Boolean, confirmedLidSignal: Boolean) {
        if (CallManager.inCallService !== this) return
        OuterCallScreen.onFlip(open)
        val call = CallManager.getPrimaryCall()
        val state = call.getStateCompat()
        when (LidCallPolicy.action(
            open, confirmedLidSignal, state == Call.STATE_RINGING,
            call != null && state != Call.STATE_DISCONNECTING && state != Call.STATE_DISCONNECTED,
            config.flipOpenAnswer, config.flipCloseEnd, CallManager.getCallAudioRoute() == AudioRoute.SPEAKER
        )) {
            LidCallPolicy.Action.ANSWER -> call?.let(CallManager::acceptRinging)
            LidCallPolicy.Action.END -> CallManager.reject()
            LidCallPolicy.Action.NONE -> Unit
        }
    }
}
