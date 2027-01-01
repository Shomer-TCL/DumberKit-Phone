package com.shomer.phone.activities

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import com.bumptech.glide.Glide
import com.bumptech.glide.request.RequestOptions
import androidx.core.os.postDelayed
import com.shomer.phone.theme.ShomerRecolored
import com.shomer.phone.dialogs.DpadRadioGroupDialog
import org.fossify.commons.extensions.*
import org.fossify.commons.helpers.*
import org.fossify.commons.models.RadioItem
import com.shomer.phone.R
import com.shomer.phone.databinding.ActivityCallBinding
import com.shomer.phone.extensions.*
import com.shomer.phone.helpers.showStatusBar
import com.shomer.phone.helpers.SLEEP_TIMER_MINUTES
import com.shomer.phone.helpers.*
import com.shomer.phone.models.AudioRoute
import com.shomer.phone.models.CallContact
import com.shomer.phone.receivers.ScreenOffAdminReceiver
import com.shomer.phone.theme.shomerLook

/**
 * The call screen for keypad phones. Ringing: Call / OK / ← answer, End / → decline, Back silences the ringing and
 * a second Back hides the screen (the call keeps ringing silently). During a call: rows for the speaker, mute, hold
 * and adding a call (↑ / ↓ and OK), the digits send tones, the red key hangs up.
 */
class CallActivity : SimpleActivity(), ShomerRecolored {
    // the phone's light / dark setting changed during a call: this screen stays as it is, only its colors change
    override fun onShomerLookChanged() {
        updateColors()
    }


    // the softkeys here are Answer / Decline, then Options / Speaker or Audio: handled below, not turned into MENU
    override val leftSoftkeyIsMenu = false

    companion object {
        private const val SCREEN_BRIGHT = 0
        private const val SCREEN_DIMMED = 1
        private const val DIM_AFTER_MS = 10_000L
        private const val DIMMED_BRIGHTNESS = 0.05f
        private const val SHADE_CHECK_DELAY_MS = 150L
        private const val SCREEN_OFF_AFTER_MS = 2_000L
        private const val WAKE_KEY_GRACE_MS = 700L
        private const val ACTION_HOLD = 1
        private const val ACTION_SWAP = 2
        // the network answers a hold request, not only the phone
        private const val HOLD_TIMEOUT_MS = 6_000L
        private const val ACTION_MERGE = 3
        private const val ACTION_ROUTE = 4
        private const val ACTION_MUTE = 5
        private const val EXTRA_DTMF_HELP = "com.shomer.phone.IN_CALL_DTMF_HELP"

        /** The call screen is resumed: the call service needn't bring it to the front again. */
        @Volatile
        internal var isShown = false
            private set

        fun getStartIntent(context: Context, showDialpad: Boolean = false): Intent {
            val openAppIntent = Intent(context, CallActivity::class.java)
            openAppIntent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (showDialpad) openAppIntent.putExtra(EXTRA_DTMF_HELP, true)
            return openAppIntent
        }
    }

    private val binding by viewBinding(ActivityCallBinding::inflate)

    private var isSpeakerOn = false
    private var isMicrophoneOff = false
    private var isCallEnded = false
    private var ringingKeyDownTime = -1L
    private var sessionCall: Call? = null
    private var lastCallerKey: CallerKey? = null
    private val callerTarget = CallUiTarget<Call>()
    private val presentation = CallPresentation<Call>()
    private val optionPress = InCallKeyPress()
    private var lastHeldKey: CallerKey? = null
    private var lastHeldState: Int? = null
    private var pendingFinish: Runnable? = null
    private var callDialog: DpadRadioGroupDialog? = null
    private var simDialog: AlertDialog? = null
    private var extraDialog: AlertDialog? = null
    private var simPrompted: Call? = null
    private var simOffered: Set<PhoneAccountHandle> = emptySet()
    private var dtmfMaskUntil = 0L
    private val dtmfMask = Runnable { if (!isDestroyed) binding.callDtmfLabel.beGone() }
    private var controlPending: Pair<Call, Int>? = null
    private var controlPendingValue: Int? = null
    private val controlTimeout = Runnable {
        val target = controlPending?.first
        val controlPendingAction = controlPending?.second
        controlPending = null
        controlPendingValue = null
        val holdUnanswered = controlPendingAction == ACTION_HOLD && target != null &&
            target.getStateCompat() == Call.STATE_ACTIVE
        if (holdUnanswered) CallManager.markHoldRefused(target)
        if (target != null && sessionCall === target && isScreenResumed && !isFinishing) {
            toast(if (holdUnanswered) R.string.port_hold_refused else R.string.port_call_action_not_confirmed)
        }
    }
    private var autoRecordStarted = false
    private var isRingingSilenced = false
    private var callContact: CallContact? = null
    private val heldCallerTarget = CallUiTarget<Call>()
    private var proximityWakeLock: PowerManager.WakeLock? = null
    private var screenOnWakeLock: PowerManager.WakeLock? = null
    private var callDuration = 0
    private var dtmfTyped = ""
    private val callDurationHandler = Handler(Looper.getMainLooper())

    private val rows get() = with(binding) { listOf(callToggleSpeaker, callToggleMicrophone, callToggleHold, callAdd, callSwap, callMerge, callManage, callRecord, callEnd) }
    private val rowIcons get() = with(binding) {
        mapOf(
            callToggleSpeaker to callToggleSpeakerIcon, callToggleMicrophone to callToggleMicrophoneIcon, callToggleHold to callToggleHoldIcon,
            callAdd to callAddIcon, callSwap to callSwapIcon, callMerge to callMergeIcon, callManage to callManageIcon, callRecord to callRecordIcon, callEnd to callEndIcon
        )
    }

    // round buttons that are switched on (speaker, mute, hold) are filled with the primary color
    private val activeRows = mutableSetOf<View>()
    private var holdLabel = R.string.hold_call
    private var speakerState = ""

    // a long call dims the screen (Android turns it off after the phone's screen timeout), the first in-call keypad press lights it up
    private val dimHandler = Handler(Looper.getMainLooper())
    private val recordTimerHandler = Handler(Looper.getMainLooper())
    private val shadeHandler = Handler(Looper.getMainLooper())
    private val screenOffHandler = Handler(Looper.getMainLooper())
    private var isScreenResumed = false
    private var screenOffScheduled = false
    private var resumedAt = 0L
    private var screenDimLevel = SCREEN_BRIGHT
    private data class DimWakePress(val deviceId: Int, val keyCode: Int, val downTime: Long)
    private var dimWakePress: DimWakePress? = null
    private val isRinging get() = CallManager.getState() == Call.STATE_RINGING && !isCallEnded

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)

        if (CallManager.getPhoneState() == NoCall) {
            finishEndedCallTask()
            return
        }

        setupEdgeToEdge(
            padTopSystem = listOf(binding.callHolder),
            padBottomSystem = listOf(binding.callHolder),
        )

        initButtons()
        updateColors()
        audioManager.mode = AudioManager.MODE_IN_CALL
        addLockScreenFlags()
        CallManager.addListener(callCallback)
        handleLaunchAction(intent)
        updateState()
    }

    /** Any key on the call screen: the screen timeout starts over, so a display going off soon after is not it. */
    override fun onUserInteraction() {
        super.onUserInteraction()
        FlipScreenFallback.markUserActivity()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchAction(intent)
        updateState()
    }

    private fun handleLaunchAction(request: Intent) {
        CallNotificationActions.acceptFromIntent(request)
        if (request.getBooleanExtra(EXTRA_DTMF_HELP, false)) {
            request.removeExtra(EXTRA_DTMF_HELP)
            if (CallManager.getState() == Call.STATE_ACTIVE) toast(R.string.port_in_call_number_keys)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            // the status bar stays on screen, the time must be readable during a call
            showStatusBar(getProperBackgroundColor())
        } else if (isScreenResumed) {
            optionPress.reset()
            // the window lost the focus while still on screen: the ear may have pulled down the notification shade
            shadeHandler.postDelayed({ closeShadeIfOpen() }, SHADE_CHECK_DELAY_MS)
        }
    }

    /**
     * Without a proximity sensor the ear touches the screen during a call and can pull down the shade (and tap the
     * quick settings). The shade is closed again right away, unless the focus is in one of this app's own dialogs.
     * StatusBarManager.collapsePanels() isn't public API, but needs only the normal EXPAND_STATUS_BAR permission.
     */
    @SuppressLint("WrongConstant")
    private fun closeShadeIfOpen() {
        if (!isScreenResumed || hasWindowFocus() || appWindowHasFocus() || isCallEnded) {
            return
        }

        try {
            val statusBar = getSystemService("statusbar")
            statusBar?.javaClass?.getMethod("collapsePanels")?.invoke(statusBar)
        } catch (ignored: Exception) {
        }
    }

    override fun onResume() {
        super.onResume()
        resumedAt = SystemClock.uptimeMillis()
        isScreenResumed = true
        isShown = true
        updateState()
    }

    override fun onPause() {
        super.onPause()
        isScreenResumed = false
        isShown = false
        optionPress.reset()
        dismissCallDialogs()
        simPrompted = null
        callDurationHandler.removeCallbacks(dtmfMask)
        callDurationHandler.removeCallbacks(updateCallDurationTask)
        binding.callDtmfLabel.beGone()
        shadeHandler.removeCallbacksAndMessages(null)
        // back to normal for any other screen
        dimHandler.removeCallbacksAndMessages(null)
        setScreenDimLevel(SCREEN_BRIGHT)
    }

    override fun onDestroy() {
        dismissCallDialogs()
        callDurationHandler.removeCallbacksAndMessages(null)
        pendingFinish = null
        controlPending = null
        controlPendingValue = null
        super.onDestroy()
        dimHandler.removeCallbacksAndMessages(null)
        screenOffHandler.removeCallbacksAndMessages(null)
        CallManager.removeListener(callCallback)
        disableProximitySensor()
        CallRecorder.onChange = null
        recordTimerHandler.removeCallbacksAndMessages(null)
        // the call may go on: the outside screen keeps showing it without this screen
        OuterCallScreen.release(this)

        if (screenOnWakeLock?.isHeld == true) {
            screenOnWakeLock!!.release()
        }
    }

    override fun onBackPressedCompat(): Boolean {
        val callState = CallManager.getState()
        if (callState == Call.STATE_CONNECTING || callState == Call.STATE_DIALING) {
            toast(R.string.call_is_being_connected)
        }

        // leaving the call screen keeps the call going, the notification brings it back
        return false
    }

    private fun initButtons() = binding.apply {
        // the D-pad keys act directly (see handleCallDpadKey), the round buttons only show what is on: no focus on them
        callRows.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS

        callAccept.setOnClickListener { acceptCall() }
        callDecline.setOnClickListener { endCall() }
        callToggleMicrophone.setOnClickListener { toggleMicrophone() }
        callToggleSpeaker.setOnClickListener { changeCallAudioRoute() }
        callToggleHold.setOnClickListener { toggleHold() }

        callAdd.setOnClickListener {
            if (!CallManager.canAddCall()) return@setOnClickListener
            Intent(applicationContext, DialpadActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY)
                startActivity(this)
            }
        }

        callSwap.setOnClickListener { requestOngoingAction(ACTION_SWAP, { CallManager.swap() }) }
        callMerge.setOnClickListener { requestOngoingAction(ACTION_MERGE, { CallManager.merge() }) }
        callManage.setOnClickListener {
            val call = CallManager.getPrimaryCall()
            if (call?.isConference() == true && call.hasCapability(Call.Details.CAPABILITY_MANAGE_CONFERENCE))
                startActivity(ConferenceActivity.forCall(this@CallActivity, call))
        }
        callEnd.setOnClickListener { endCall() }
        callRecord.setOnClickListener { toggleRecording() }

        // with touch input allowed, the diamond's icons do what their arrow keys do
        callDpadUp.setOnClickListener { if (canToggleRecording()) toggleRecording() }
        callDpadDown.setOnClickListener { callToggleMicrophone.performClick() }
        callDpadLeft.setOnClickListener { dpadLeftRow()?.performClick() }
        callDpadRight.setOnClickListener { pressDpadRight() }
        callDpadSpeaker.setOnClickListener { callToggleSpeaker.performClick() }
        CallRecorder.onChange = { recording ->
            runOnUiThread {
                if (recording) {
                    binding.callRecord.beVisible()
                }
                setRowActive(binding.callRecord, recording)
                updateRecordTimer()
            }
        }
        if (CallRecorder.isRecording) {
            setRowActive(callRecord, true)
        }
        updateRecordTimer()
    }

    /** "● REC 01:23" under the caller while the call is recorded, ticking each second; gone when it stops. */
    private val recordTimerTick = object : Runnable {
        override fun run() {
            updateRecordTimer()
        }
    }

    private fun updateRecordTimer() {
        recordTimerHandler.removeCallbacks(recordTimerTick)
        val label = binding.callRecordTimerLabel
        val startedAt = CallRecorder.startedAt
        if (!CallRecorder.isRecording || startedAt == 0L || isDestroyed) {
            label.beGone()
            return
        }
        val seconds = ((android.os.SystemClock.elapsedRealtime() - startedAt) / 1000).toInt().coerceAtLeast(0)
        label.text = getString(R.string.port_rec_timer, seconds.getFormattedDuration())
        label.beVisible()
        recordTimerHandler.postDelayed(recordTimerTick, 1000L)
    }

    // ---- recording ----

    private fun toggleRecording() {
        if (CallRecorder.isRecording) {
            CallRecorder.stop(this)
            return
        }
        if (!canToggleRecording()) return
        val recordingTarget = sessionCall ?: return
        handlePermission(PERMISSION_RECORD_AUDIO) { granted ->
            if (isDestroyed || isFinishing || sessionCall !== recordingTarget) return@handlePermission
            if (granted && canToggleRecording()) {
                CallRecorder.start(this, recordingTarget)
            } else {
                toast(R.string.port_record_no_permission)
            }
        }
    }

    /** Settings, Record every call: starts on its own once the call is answered (only with the microphone allowed). */
    private fun startAutoRecording() {
        if (CallRecorder.canRecordCalls(this) && config.recordEveryCall && !CallRecorder.isRecording &&
            !autoRecordStarted && hasPermission(PERMISSION_RECORD_AUDIO)) {
            val recordingTarget = sessionCall ?: return
            autoRecordStarted = CallRecorder.start(this, recordingTarget)
        }
    }

    private fun updateColors() = binding.apply {
        val textColor = getProperTextColor()
        callHolder.setBackgroundColor(getProperBackgroundColor())
        showStatusBar(getProperBackgroundColor())
        callHolder.allTextViews().forEach { it.setTextColor(textColor) }
        callSimImage.applyColorFilter(textColor)
        updateRowColors()
        callDivider.setBackgroundColor(textColor)
        callSimId.setTextColor(textColor.getContrastColor())

        val green = dpadSaveGreen()
        val red = dpadCancelRed()
        callAcceptIcon.applyColorFilter(green)
        callDeclineIcon.applyColorFilter(red)
    }

    /** Round buttons: switched on = primary color, hang up = red, the rest a faint circle. */
    private fun updateRowColors() {
        val textColor = getProperTextColor()
        val primary = getProperPrimaryColor()
        val red = dpadCancelRed()
        rowIcons.forEach { (row, icon) ->
            val fill = when {
                row == binding.callEnd -> red
                row in activeRows -> primary
                else -> shomerLook().chip
            }
            icon.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(fill)
            }
            icon.applyColorFilter(if (row == binding.callEnd || row in activeRows) fill.getContrastColor() else textColor)
        }
        updateDpadDiamond()
    }

    private fun setRowActive(row: View, active: Boolean) {
        if (active) activeRows.add(row) else activeRows.remove(row)
        updateRowColors()
    }

    // ---- the D-pad during a call ----

    /** What ← does now: swap with two calls, else add a call; null when it can't be used right now. */
    private fun dpadLeftRow(): View? = binding.run {
        val row = if (callSwap.isVisible()) callSwap else callAdd
        row.takeIf { it.isVisible() && it.isEnabled && (it !== callSwap || CallManager.canSwap()) }
    }

    /** What → does now: merge with two calls, else hold or resume (a merged conference too). */
    private fun dpadRightRow(): View? = binding.run {
        val row = if (callMerge.isVisible()) callMerge else callToggleHold
        row.takeIf { it.isVisible() && it.isEnabled &&
            (if (it === callMerge) CallManager.canMerge() else CallManager.canToggleHold()) }
    }

    /** Hold that can't work right now says why instead of doing nothing. */
    private fun pressDpadRight() {
        val row = dpadRightRow()
        if (row != null) row.performClick() else if (!binding.callMerge.isVisible()) explainHold()
    }

    private fun explainHold() {
        when (CallManager.holdStatus()) {
            CallControlPolicy.Hold.NOT_CONNECTED -> toast(R.string.port_hold_not_connected)
            CallControlPolicy.Hold.EMERGENCY -> toast(R.string.port_hold_emergency)
            CallControlPolicy.Hold.READY -> Unit
        }
    }

    /** Recording can start once the call is answered, and stop any time. */
    private fun canToggleRecording() = CallRecorder.isRecording ||
        (config.showRecordButton && CallRecorder.canRecordCalls(this) &&
            CallManager.getPrimaryCall()?.getStateCompat() == Call.STATE_ACTIVE)

    /**
     * ↑ record, ↓ mute, ← add call (swap with two calls), → hold (merge with two calls). OK does nothing: the speaker
     * is on the right softkey and in Call options. The key that woke the display up is skipped, like the green key's.
     */
    private fun handleCallDpadKey(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0 || SystemClock.uptimeMillis() - resumedAt <= WAKE_KEY_GRACE_MS) {
            return true
        }

        binding.apply {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> if (canToggleRecording()) toggleRecording()
                KeyEvent.KEYCODE_DPAD_DOWN -> callToggleMicrophone.performClick()
                KeyEvent.KEYCODE_DPAD_LEFT -> dpadLeftRow()?.performClick()
                KeyEvent.KEYCODE_DPAD_RIGHT -> pressDpadRight()
            }
        }
        return true
    }

    /**
     * The on-screen D-pad diamond: at each corner the icon of what its arrow key does now (copied from the hidden round
     * button it presses), filled with the primary color when it is on, faint when it can't be used; the OK ring in the
     * middle stays empty (OK does nothing). The speaker next to it mirrors the right softkey.
     */
    private fun updateDpadDiamond() = binding.apply {
        val up = if (CallRecorder.isRecording) R.string.port_dpad_stop_record else R.string.port_dpad_record
        val down = if (isMicrophoneOff) R.string.port_dpad_unmute else R.string.port_dpad_mute
        val left = if (callSwap.isVisible()) R.string.port_dpad_swap else R.string.port_dpad_add_call
        val right = when {
            callMerge.isVisible() -> R.string.port_dpad_merge
            holdLabel == R.string.resume_call -> R.string.port_dpad_resume
            else -> R.string.port_dpad_hold
        }

        val textColor = getProperTextColor()
        callDpadDiamond.background?.mutate()?.setTint(shomerLook().run { if (light) chip else textColor.adjustAlpha(0.08f) })
        callDpadOk.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setStroke(resources.displayMetrics.density.times(2).toInt().coerceAtLeast(1), textColor.adjustAlpha(0.35f))
        }

        callDpadUp.beVisibleIf(CallRecorder.isRecording ||
            (config.showRecordButton && CallRecorder.canRecordCalls(this@CallActivity)))
        setDpadIcon(callDpadUp, callRecordIcon, callRecord, getString(R.string.port_dpad_key_up, getString(up)), canToggleRecording())
        setDpadIcon(callDpadDown, callToggleMicrophoneIcon, callToggleMicrophone, getString(R.string.port_dpad_key_down, getString(down)),
            CallManager.getState() == Call.STATE_ACTIVE)
        val leftRow = if (callSwap.isVisible()) callSwap else callAdd
        setDpadIcon(callDpadLeft, if (leftRow == callSwap) callSwapIcon else callAddIcon, leftRow,
            getString(R.string.port_dpad_key_left, getString(left)), dpadLeftRow() != null)
        val rightRow = if (callMerge.isVisible()) callMerge else callToggleHold
        setDpadIcon(callDpadRight, if (rightRow == callMerge) callMergeIcon else callToggleHoldIcon, rightRow,
            getString(R.string.port_dpad_key_right, getString(right)), dpadRightRow() != null)
        setDpadIcon(callDpadSpeaker, callToggleSpeakerIcon, callToggleSpeaker, rowLabel(callToggleSpeaker), routeAvailable())
    }

    /** One icon of the diamond: the round button's own picture, filled when that button is on. */
    private fun setDpadIcon(icon: ImageView, source: ImageView, row: View, description: CharSequence, usable: Boolean) {
        val textColor = getProperTextColor()
        val active = row in activeRows
        val fill = if (active) getProperPrimaryColor() else Color.TRANSPARENT
        icon.setImageDrawable(source.drawable?.constantState?.newDrawable()?.mutate())
        icon.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
        }
        icon.applyColorFilter(if (active) fill.getContrastColor() else textColor)
        icon.contentDescription = description
        icon.alpha = if (usable) 1.0f else LOWER_ALPHA
    }

    private fun rowLabel(row: View): CharSequence = binding.run {
        val onOff = { view: View -> getString(if (view in activeRows) R.string.dpad_on else R.string.dpad_off) }
        when (row) {
            callToggleSpeaker -> "${callToggleSpeaker.contentDescription}: $speakerState"
            callToggleMicrophone -> "${getString(R.string.dpad_mute)}: ${onOff(callToggleMicrophone)}"
            callToggleHold -> when (CallManager.holdStatus()) {
                CallControlPolicy.Hold.READY -> getString(holdLabel)
                CallControlPolicy.Hold.NOT_CONNECTED -> getString(R.string.port_hold_row_not_connected, getString(holdLabel))
                CallControlPolicy.Hold.EMERGENCY -> getString(R.string.port_hold_row_emergency, getString(holdLabel))
            }
            callRecord -> "${getString(R.string.port_record_call)}: ${onOff(callRecord)}"
            else -> row.contentDescription ?: ""
        }
    }

    /**
     * The left softkey (or Menu) during a call: every action of the call screen in one list, moved through with ↑ / ↓
     * and picked with OK, the hang-up timer at its end.
     */
    private fun showCallOptions() {
        val initialCall = CallManager.getPrimaryCall() ?: return
        val initialSecond = (CallManager.getPhoneState() as? TwoCalls)?.onHold
        // Hold is always in the list: when it can't work now it is faint and says why.
        val usable = rows.filter { isUsableCallOption(it) || (it == binding.callToggleHold && it.isVisible()) }
        val faint = usable.indices.filterNot { isUsableCallOption(usable[it]) }.toSet()
        val audioAtOpen = audioMenuSnapshot()
        val items = ArrayList<RadioItem>()
        usable.forEachIndexed { index, row -> items.add(RadioItem(index, rowLabel(row).toString())) }
        items.add(RadioItem(usable.size, getString(R.string.port_call_details)))
        if (initialCall.getStateCompat() in listOf(Call.STATE_ACTIVE, Call.STATE_HOLDING))
            items.add(RadioItem(usable.size + 1, getString(R.string.port_sleep_timer)))
        showOwnedRadio(items, -1, R.string.port_call_options, faint) {
            if (isCallEnded || CallManager.getPrimaryCall() !== initialCall ||
                (CallManager.getPhoneState() as? TwoCalls)?.onHold !== initialSecond
            ) {
                return@showOwnedRadio
            }
            val picked = usable.getOrNull(it as Int)
            if (picked != null) {
                // The calls may have changed while the list was open: skip a row that is gone or greyed out now.
                if (picked == binding.callToggleSpeaker &&
                    (!isUsableCallOption(picked) || audioAtOpen != audioMenuSnapshot())) {
                    toast(R.string.port_audio_route_unavailable)
                } else if (isUsableCallOption(picked)) {
                    picked.performClick()
                } else if (picked == binding.callToggleHold) {
                    explainHold()
                }
            } else if (it == usable.size) showCallDetails(initialCall)
            else showSleepTimerDialog(initialCall)
        }
    }

    private fun showCallDetails(call: Call) {
        if (!isCurrentCall(call) || !isScreenResumed) return
        val contact = callContact ?: getCallerPlaceholder(this, call)
        val details = listOf(contact.name, contact.number.takeIf { it != contact.name }.orEmpty(),
            contact.numberLabel, binding.callStatusLabel.text.toString())
            .filter { it.isNotBlank() }.joinToString("\n\n")
        extraDialog = AlertDialog.Builder(this).setTitle(R.string.port_call_details).setMessage(details)
            .setPositiveButton(android.R.string.ok, null).show().also { it.applyOwnedKeypadWindow(this) }
    }

    private fun dismissCallDialogs() {
        callDialog?.dismiss()
        simDialog?.dismiss()
        extraDialog?.dismiss()
        callDialog = null
        simDialog = null
        extraDialog = null
    }

    private fun showOwnedRadio(items: ArrayList<RadioItem>, checked: Int, title: Int, faint: Set<Int> = emptySet(),
        choose: (Any) -> Unit) {
        if (!isScreenResumed || isFinishing || isDestroyed || callDialog?.isShowing() == true ||
            simDialog?.isShowing == true || extraDialog?.isShowing == true || items.isEmpty()) return
        val call = sessionCall ?: return
        val other = (CallManager.getPhoneState() as? TwoCalls)?.onHold
        val token = presentation.generation
        callDialog = DpadRadioGroupDialog(this, items, checked, title, faintItemIds = faint) {
            val second = (CallManager.getPhoneState() as? TwoCalls)?.onHold
            if (isScreenResumed && presentation.matches(token, CallManager.getPrimaryCall(), second,
                    CallManager.getState()) && isCurrentCall(call)) choose(it)
        }
    }

    private fun isUsableCallOption(row: View): Boolean = binding.run {
        row.isVisible() && row.isEnabled && when (row) {
            callToggleHold -> CallManager.canToggleHold()
            callSwap -> CallManager.canSwap()
            callMerge -> CallManager.canMerge()
            callAdd -> CallManager.canAddCall()
            callToggleMicrophone -> CallManager.getState() == Call.STATE_ACTIVE
            callToggleSpeaker -> routeAvailable()
            else -> true
        }
    }

    /** Once per call: 2 s after it starts (dialing or answered) the display goes off, there's no proximity sensor. */
    private fun scheduleScreenOff() {
        // with a proximity sensor the display goes off at the ear by itself
        if (hasProximitySensor()) {
            return
        }

        if (!screenOffScheduled) {
            screenOffScheduled = true
            screenOffHandler.postDelayed({ turnScreenOff() }, SCREEN_OFF_AFTER_MS)
        }
    }

    /** The display really off (device admin, see ScreenOffAdminReceiver), only during a call. */
    private fun turnScreenOff() {
        if (isScreenResumed && !isCallEnded && !isRinging && binding.ongoingCallHolder.isVisible()) {
            FlipScreenFallback.markAppScreenOff()
            ScreenOffAdminReceiver.turnScreenOff(this)
        }
    }

    // ---- dimming during a long call ----

    /** Restarts the countdown to dim the screen; only during a call, not while it rings. */
    private fun restartDimTimer() {
        dimHandler.removeCallbacksAndMessages(null)
        if (isRinging || isCallEnded || !binding.ongoingCallHolder.isVisible()) {
            setScreenDimLevel(SCREEN_BRIGHT)
            return
        }

        dimHandler.postDelayed({ setScreenDimLevel(SCREEN_DIMMED) }, DIM_AFTER_MS)
        // turning the display off is left to Android's own screen timeout from the phone's settings
    }

    /** Dimmed = the lowest backlight; the display itself turns off after the phone's screen timeout. */
    private fun setScreenDimLevel(level: Int) {
        if (screenDimLevel == level) {
            return
        }

        screenDimLevel = level
        window.attributes = window.attributes.apply {
            screenBrightness = when (level) {
                SCREEN_DIMMED -> DIMMED_BRIGHTNESS
                else -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
        }
    }

    private fun View.allTextViews(): List<TextView> = when (this) {
        is TextView -> listOf(this)
        is android.view.ViewGroup -> (0 until childCount).flatMap { getChildAt(it).allTextViews() }
        else -> emptyList()
    }

    // ---- keys ----

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // A wake-only key stays owned through repeats and release, even if another call starts ringing.
        val wakeIdentity = DimWakePress(event.deviceId, event.keyCode, event.downTime)
        if (dimWakePress == wakeIdentity) {
            if (event.action == KeyEvent.ACTION_UP) dimWakePress = null
            return true
        }

        if (isRinging) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                ringingKeyDownTime = event.downTime
            }
            return handleRingingKey(event)
        }

        // the rest of a press that began while the call was ringing (it answered or declined it): its key up must not
        // also open the Call options or switch the speaker on the screen that follows
        if (event.downTime == ringingKeyDownTime) {
            return true
        }

        // the green key turns the display off during a call; the key that woke the display up (it may come in right
        // after) doesn't turn it off again
        if (event.keyCode == KeyEvent.KEYCODE_CALL && screenDimLevel == SCREEN_BRIGHT && binding.ongoingCallHolder.isVisible() && !isCallEnded) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && SystemClock.uptimeMillis() - resumedAt > WAKE_KEY_GRACE_MS) {
                turnScreenOff()
            }
            return true
        }

        // A dimmed display wakes without also invoking an in-call action. Dedicated End and OS keys
        // still work, so hanging up and changing volume do not require a second press.
        val wakeOnlyKey = when (event.keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_CALL, KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_SOFT_LEFT, KeyEvent.KEYCODE_SOFT_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_STAR, KeyEvent.KEYCODE_POUND -> true
            else -> false
        }
        if (screenDimLevel != SCREEN_BRIGHT && wakeOnlyKey) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !event.isCanceled) {
                dimWakePress = wakeIdentity
                optionPress.reset()
                if (event.keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 ||
                    event.keyCode == KeyEvent.KEYCODE_STAR || event.keyCode == KeyEvent.KEYCODE_POUND
                ) FlipWatcher.learnOpen(this)
                setScreenDimLevel(SCREEN_BRIGHT)
                restartDimTimer()
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            setScreenDimLevel(SCREEN_BRIGHT)
            restartDimTimer()
        }

        val char = when (event.keyCode) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> '0' + (event.keyCode - KeyEvent.KEYCODE_0)
            KeyEvent.KEYCODE_STAR -> '*'
            KeyEvent.KEYCODE_POUND -> '#'
            else -> null
        }

        if (char != null) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                // the inner keypad can only be pressed with the flip open
                FlipWatcher.learnOpen(this)
            }
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !isCallEnded) {
                dialpadPressed(char)
            }
            return true
        }

        when (event.keyCode) {
            KeyEvent.KEYCODE_ENDCALL -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    endCall()
                }
                return true
            }

            // nothing to call during a call
            KeyEvent.KEYCODE_CALL -> return true

            // the left softkey is the Menu here too: the call's options (the hang-up timer is one of them)
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SOFT_LEFT -> {
                if (matchedOptionRelease(event) && !isCallEnded && binding.ongoingCallHolder.isVisible()) {
                    showCallOptions()
                }
                return true
            }

            // the right softkey: speaker on or off (the choice of routes with Bluetooth connected)
            KeyEvent.KEYCODE_SOFT_RIGHT -> {
                if (matchedOptionRelease(event) && !isCallEnded && binding.ongoingCallHolder.isVisible()) {
                    changeCallAudioRoute()
                }
                return true
            }

            // the D-pad diamond: each arrow is one action, nothing to move between; OK does nothing
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (isCallEnded || !binding.ongoingCallHolder.isVisible()) {
                    return true
                }
                return handleCallDpadKey(event)
            }
        }

        return super.dispatchKeyEvent(event)
    }

    private fun matchedOptionRelease(event: KeyEvent): Boolean = when (event.action) {
        KeyEvent.ACTION_DOWN -> {
            if (event.repeatCount == 0 && !event.isCanceled)
                optionPress.arm(event.deviceId, event.keyCode, event.downTime, presentation.generation)
            false
        }
        KeyEvent.ACTION_UP -> optionPress.release(event.deviceId, event.keyCode, event.downTime,
            presentation.generation, event.isCanceled)
        else -> false
    }

    // Physical Flip 2 Back is a matched-release silence/hide gesture, not platform gesture Back.
    @SuppressLint("GestureBackNavigation")
    private fun handleRingingKey(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        val anyKey = config.answerWith == ANSWER_WITH_ANY_KEY
        when (event.keyCode) {
            // the softkeys, as their labels say: left answers ("any key": it opens the decline-with-a-message
            // choices, as Menu does, since every other key answers then), right declines
            KeyEvent.KEYCODE_SOFT_LEFT -> {
                if (anyKey || needsWaitingDecision()) {
                    if (matchedOptionRelease(event)) showDeclineChoices()
                } else if (down) {
                    acceptCall()
                }
                return true
            }

            KeyEvent.KEYCODE_SOFT_RIGHT -> {
                if (down) {
                    endCall()
                }
                return true
            }

            // the red key always declines, in every mode
            KeyEvent.KEYCODE_ENDCALL -> {
                if (down) {
                    endCall()
                }
                return true
            }

            KeyEvent.KEYCODE_CALL -> {
                if (down) {
                    acceptCall()
                }
                return true
            }

            // opened on key up: a dialog opened on key down gets the key up and stops reacting to keys; with "any key"
            // ↓ answers, so only Menu opens the choices then
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && anyKey) {
                    if (down) {
                        acceptCall()
                    }
                    return true
                }
                if (matchedOptionRelease(event)) {
                    showDeclineChoices()
                }
                return true
            }

            KeyEvent.KEYCODE_BACK -> {
                if (matchedOptionRelease(event)) {
                    if (!isRingingSilenced) {
                        silenceRinging()
                    } else {
                        // hidden, the call keeps ringing silently; the notification or the phone app brings it back
                        finish()
                    }
                }
                return true
            }

            // the volume keys keep working (Android silences the ringing with them too)
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> return super.dispatchKeyEvent(event)
        }

        // "any key": every other key answers (the D-pad, OK, the digits, * and #); "Talk key only": they do nothing
        if (anyKey && isAnswerKey(event.keyCode)) {
            if (down) {
                acceptCall()
            }
            return true
        }

        // no accidental actions while it rings
        return true
    }

    // Classification only: a physical Back key must never answer a ringing call.
    @SuppressLint("GestureBackNavigation")
    private fun isAnswerKey(keyCode: Int) = when (keyCode) {
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ENDCALL, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_POWER,
        KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
        KeyEvent.KEYCODE_CAMERA, KeyEvent.KEYCODE_FOCUS, KeyEvent.KEYCODE_HOME -> false

        else -> true
    }

    /** Decline with a message, or with a second call ringing during a call the choices for it. */
    private fun showDeclineChoices() {
        if (CallManager.hasWaitingCall()) {
            showWaitingCallChoices()
        } else {
            declineWithMessage()
        }
    }

    private fun waitingPair(ringing: Call, other: Call): Boolean =
        isStillRinging(ringing) && (CallManager.getPhoneState() as? TwoCalls)?.onHold === other &&
            other.getStateCompat() in listOf(Call.STATE_ACTIVE, Call.STATE_HOLDING)

    private var pendingWaitingEnd: Pair<Call, Call>? = null
    private val waitEndTimeout = Runnable {
        if (pendingWaitingEnd != null) {
            pendingWaitingEnd = null
            if (isScreenResumed) toast(R.string.port_waiting_end_not_confirmed)
        }
    }

    private fun showWaitingCallChoices() {
        val waiting = CallManager.getPhoneState() as? TwoCalls ?: return
        val ringing = waiting.active
        val other = waiting.onHold
        if (!isStillRinging(ringing)) return
        val choices = arrayListOf<RadioItem>()
        if (waitingPair(ringing, other)) {
            if (CallManager.canAnswerWithoutEnding(ringing)) choices.add(RadioItem(0, getString(R.string.port_answer_hold_current)))
            choices.add(RadioItem(1, getString(R.string.port_answer_end_current)))
        }
        if (canReplyByText(ringing)) choices.add(RadioItem(2, getString(R.string.port_decline_with_message)))
        choices.add(RadioItem(3, getString(R.string.port_decline_waiting)))
        showOwnedRadio(choices, -1, R.string.port_call_waiting) {
            if (!isStillRinging(ringing)) return@showOwnedRadio
            when (it as Int) {
                0 -> if (waitingPair(ringing, other) && !CallManager.acceptRinging(ringing))
                    toast(R.string.port_call_action_not_available)
                1 -> if (waitingPair(ringing, other)) confirmEndOther(ringing, other)
                2 -> declineWithMessage(ringing)
                3 -> requestTelecomAction { ringing.reject(false, null) }
            }
        }
    }

    private fun confirmEndOther(ringing: Call, other: Call) {
        confirmCallAction(R.string.port_answer_end_current, getString(R.string.port_waiting_end_explanation)) {
            if (!waitingPair(ringing, other) || pendingWaitingEnd != null) return@confirmCallAction
            if (requestTelecomAction { other.disconnect() }) {
                pendingWaitingEnd = ringing to other
                callDurationHandler.postDelayed(waitEndTimeout, 4_000L)
                toast(R.string.port_waiting_ending_current)
            }
        }
    }

    private fun maybeAnswerAfterEnd(removed: Call? = null) {
        val (ringing, other) = pendingWaitingEnd ?: return
        val currentPair = CallManager.getPhoneState() as? TwoCalls
        if (!isStillRinging(ringing) || (currentPair != null && currentPair.onHold !== other)) {
            pendingWaitingEnd = null
            callDurationHandler.removeCallbacks(waitEndTimeout)
            return
        }
        if ((removed === other || other.getStateCompat() == Call.STATE_DISCONNECTED || currentPair == null) &&
            CallManager.canAnswerWithoutEnding(ringing)) {
            pendingWaitingEnd = null
            callDurationHandler.removeCallbacks(waitEndTimeout)
            if (!CallManager.acceptRinging(ringing)) toast(R.string.port_call_action_not_available)
        }
    }

    private fun canReplyByText(call: Call): Boolean = isStillRinging(call) &&
        call.hasCapability(Call.Details.CAPABILITY_RESPOND_VIA_TEXT) &&
        call.details.handlePresentation == TelecomManager.PRESENTATION_ALLOWED &&
        call.details.handle?.scheme == "tel" && !call.details.handle?.schemeSpecificPart.isNullOrBlank()

    private fun declineWithMessage(expected: Call? = CallManager.getPrimaryCall()) {
        val ringing = expected ?: return
        if (!canReplyByText(ringing)) {
            toast(R.string.port_reply_text_unavailable)
            return
        }
        val replies = config.quickReplies.take(12)
        val choices = ArrayList(replies.mapIndexed { index, reply -> RadioItem(index, reply) })
        choices.add(RadioItem(replies.size, getString(R.string.port_write_message)))
        showOwnedRadio(choices, -1, R.string.port_decline_with_message) {
            if (!canReplyByText(ringing)) return@showOwnedRadio
            val reply = replies.getOrNull(it as Int)
            if (reply != null) confirmReply(ringing, reply) else writeReply(ringing)
        }
    }

    private fun writeReply(ringing: Call) {
        if (!canReplyByText(ringing)) return
        val field = android.widget.EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 3
            filters = arrayOf(android.text.InputFilter.LengthFilter(480))
        }
        val dialog = AlertDialog.Builder(this).setTitle(R.string.port_write_message)
            .setView(field).setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (canReplyByText(ringing)) confirmReply(ringing, field.text.toString())
            }.create()
        extraDialog = dialog
        dialog.show()
        dialog.applyOwnedKeypadWindow(this)
        field.requestFocus()
    }

    private fun confirmReply(ringing: Call, raw: String) {
        val reply = raw.trim().take(480).takeIf { it.isNotBlank() } ?: return
        if (!canReplyByText(ringing)) return
        confirmCallAction(R.string.port_decline_with_message, reply) {
            if (canReplyByText(ringing) && requestTelecomAction { ringing.reject(true, reply) })
                toast(R.string.port_decline_with_message_requested)
        }
    }

    private fun confirmCallAction(title: Int, message: String, confirmed: () -> Unit) {
        if (!isScreenResumed || isFinishing || isDestroyed) return
        val dialog = AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ -> if (isScreenResumed && !isFinishing) confirmed() }
            .create()
        extraDialog = dialog
        dialog.show()
        dialog.applyOwnedKeypadWindow(this)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.apply {
            isFocusableInTouchMode = true
            requestFocus()
        }
    }

    private fun isStillRinging(expected: Call): Boolean =
        !isFinishing && !isDestroyed && !isCallEnded &&
            CallManager.getPrimaryCall() === expected && expected.getStateCompat() == Call.STATE_RINGING

    private inline fun requestTelecomAction(request: () -> Unit): Boolean = try {
        request()
        true
    } catch (_: RuntimeException) {
        if (isScreenResumed) toast(R.string.port_call_action_not_available)
        false
    }

    /** Only the ringing (and vibration) stops, the call still waits to be answered. */
    @SuppressLint("MissingPermission")
    private fun silenceRinging() {
        isRingingSilenced = true
        try {
            (getSystemService(Context.TELECOM_SERVICE) as TelecomManager).silenceRinger()
        } catch (ignored: Exception) {
        }
        binding.callSilencedLabel.beVisible()
    }

    private fun dialpadPressed(char: Char) {
        if (CallManager.getState() != Call.STATE_ACTIVE) {
            toast(R.string.port_dtmf_needs_active_call)
            return
        }
        if (!CallManager.keypad(char)) {
            toast(R.string.port_dtmf_busy)
            return
        }
        val now = SystemClock.uptimeMillis()
        if (now >= dtmfMaskUntil) dtmfTyped = ""
        dtmfTyped = (dtmfTyped + "•").takeLast(12)
        dtmfMaskUntil = now + 2_500L
        binding.callDtmfLabel.text = getString(R.string.port_dtmf_keypad_entry, dtmfTyped)
        binding.callDtmfLabel.beVisible()
        callDurationHandler.removeCallbacks(dtmfMask)
        callDurationHandler.postDelayed(dtmfMask, 2_500L)
    }

    // ---- audio ----

    private fun routes() = CallManager.getSupportedAudioRoutes().map { it.route }

    private fun audioMenuSnapshot() =
        CallAudioRoutePolicy.menuSnapshot(CallManager.getCallAudioRoute()?.route, routes())

    private fun routeAvailable() = CallManager.getState() in listOf(Call.STATE_ACTIVE, Call.STATE_HOLDING,
        Call.STATE_DIALING, Call.STATE_CONNECTING) && routes().isNotEmpty()

    private fun changeCallAudioRoute() {
        val call = sessionCall ?: return
        if (!routeAvailable() || !isCurrentCall(call)) {
            toast(R.string.port_audio_route_unavailable)
            return
        }
        val supported = routes()
        val current = CallManager.getCallAudioRoute()?.route
        if (CallAudioRoutePolicy.opensPicker(supported, current)) {
            showAudioRouteChooser(call, supported)
        } else {
            val next = if (current == CallAudioState.ROUTE_SPEAKER) otherAudioRoute(supported)
                else CallAudioState.ROUTE_SPEAKER
            if (next == null) toast(R.string.port_audio_route_unavailable) else requestAudioRoute(call, next)
        }
    }

    private fun otherAudioRoute(supported: List<Int>): Int? =
        listOf(CallAudioState.ROUTE_WIRED_HEADSET, CallAudioState.ROUTE_EARPIECE)
            .firstOrNull { it in supported }

    private fun showAudioRouteChooser(call: Call, supported: List<Int>) {
        val current = CallManager.getCallAudioRoute()
        val offered = CallAudioRoutePolicy.pickerRoutes(supported)
        val items = offered.sortedDescending().mapNotNull { AudioRoute.fromRoute(it) }.map { RadioItem(it.route, getString(it.stringRes)) }
        showOwnedRadio(ArrayList(items), current?.route ?: -1, R.string.choose_audio_route) { value ->
            val selected = value as? Int ?: return@showOwnedRadio
            if (!isCurrentCall(call) || !CallAudioRoutePolicy.maySelect(selected, offered, routes(), call, CallManager.getPrimaryCall())) {
                toast(R.string.port_audio_route_unavailable)
                return@showOwnedRadio
            }
            if (selected != CallManager.getCallAudioRoute()?.route) requestAudioRoute(call, selected)
        }
    }

    private fun requestAudioRoute(call: Call, route: Int) {
        requestOngoingAction(ACTION_ROUTE, value = route) { CallManager.setAudioRouteFor(call, route) }
    }

    private fun updateCallAudioState(route: AudioRoute?) {
        isMicrophoneOff = CallManager.isMuted()
        updateMicrophoneRow()
        isSpeakerOn = route == AudioRoute.SPEAKER
        val picker = CallAudioRoutePolicy.opensPicker(routes(), route?.route)
        binding.apply {
            callToggleSpeaker.contentDescription =
                getString(if (picker) R.string.choose_audio_route else R.string.dpad_speaker)
            speakerState = route?.let { getString(it.stringRes) }.orEmpty()
            callToggleSpeakerIcon.setImageResource(
                if (route == AudioRoute.WIRED_HEADSET) R.drawable.ic_volume_down_vector
                else route?.iconRes ?: R.drawable.ic_volume_down_vector)
            setRowActive(callToggleSpeaker, isSpeakerOn || route == AudioRoute.BLUETOOTH)
        }
        if (isSpeakerOn) disableProximitySensor()
        else if (route != null && sessionCall != null) enableProximitySensor()
        updateSoftkeyLabels()
        if (route != null) acknowledgeControls()
    }

    private fun toggleMicrophone() {
        val call = sessionCall ?: return
        if (call.getStateCompat() != Call.STATE_ACTIVE) return
        val next = !CallManager.isMuted()
        requestOngoingAction(ACTION_MUTE, value = if (next) 1 else 0) { CallManager.setMuted(call, next) }
    }

    private fun updateMicrophoneRow() = setRowActive(binding.callToggleMicrophone, isMicrophoneOff)

    private fun toggleHold() = requestOngoingAction(ACTION_HOLD) { CallManager.toggleHold() }

    private fun requestOngoingAction(action: Int, request: () -> Boolean) =
        requestOngoingAction(action, value = null, request = request)

    private fun requestOngoingAction(action: Int, value: Int?, request: () -> Boolean) {
        val call = sessionCall ?: return
        if (!isCurrentCall(call)) return
        if (controlPending != null) {
            toast(R.string.port_call_action_waiting)
            return
        }
        val previousState = call.getStateCompat()
        if (!request()) {
            toast(R.string.port_call_action_not_available)
            return
        }
        controlPending = call to action
        controlPendingValue = if (action == ACTION_HOLD) previousState else value
        callDurationHandler.postDelayed(controlTimeout, if (action == ACTION_HOLD) HOLD_TIMEOUT_MS else 3_000L)
        acknowledgeControls()
    }

    private fun acknowledgeControls() {
        val (call, action) = controlPending ?: return
        val satisfied = when (action) {
            ACTION_HOLD -> controlPendingValue != call.getStateCompat()
            ACTION_SWAP -> !isCurrentCall(call)
            ACTION_MERGE -> !isCurrentCall(call) || call.isConference() && !CallManager.canMerge()
            ACTION_ROUTE -> controlPendingValue == CallManager.getCallAudioRoute()?.route
            ACTION_MUTE -> controlPendingValue == (if (CallManager.isMuted()) 1 else 0)
            else -> false
        }
        if (satisfied) {
            controlPending = null
            controlPendingValue = null
            callDurationHandler.removeCallbacks(controlTimeout)
        }
    }

    private fun isCurrentCall(call: Call): Boolean = sessionCall === call && CallManager.getPrimaryCall() === call &&
        !isCallEnded && !isFinishing && !isDestroyed

    private fun updateHoldRow(isOnHold: Boolean) = binding.apply {
        holdLabel = if (isOnHold) R.string.resume_call else R.string.hold_call
        callToggleHold.contentDescription = getString(holdLabel)
        callToggleHoldIcon.setImageResource(if (isOnHold) R.drawable.ic_phone_vector else R.drawable.ic_pause_vector)
        setRowActive(callToggleHold, isOnHold)
        holdStatusLabel.beVisibleIf(isOnHold)
    }

    // ---- caller ----

    private fun updateOtherPersonsInfo() {
        val contact = callContact ?: return
        binding.apply {
            val (name, _, number, numberLabel) = contact
            callerNameLabel.text = name.ifEmpty { getString(R.string.unknown_caller) }
            if (number.isNotEmpty() && number != name) {
                callerNumber.text = if (numberLabel.isNotEmpty()) "$number - $numberLabel" else number
                callerNumber.beVisible()
            } else {
                callerNumber.beGone()
            }
        }
    }

    /** Only a real contact photo is shown, in a circle; without one (or for a conference) the middle stays empty. */
    private fun updateCallerAvatar(contact: CallContact, isConference: Boolean) {
        if (isFinishing || isDestroyed) {
            return
        }

        val avatar = binding.callerAvatar
        if (!isConference && contact.photoUri.isNotEmpty()) {
            avatar.beVisible()
            Glide.with(this)
                .load(contact.photoUri)
                .apply(RequestOptions.circleCropTransform())
                .into(avatar)
        } else {
            avatar.beGone()
        }
    }

    private fun getContactNameOrNumber(contact: CallContact): String {
        return contact.name.ifEmpty {
            contact.number.ifEmpty {
                getString(R.string.unknown_caller)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun checkCalledSIMCard(call: Call) {
        binding.callSimId.beGone()
        binding.callSimImage.beGone()
        val handle = call.details.accountHandle ?: return
        if (!isCurrentCall(call)) return
        try {
            val options = getAvailableSIMCardLabels()
            val sim = options.takeIf { it.size > 1 }?.firstOrNull { it.handle == handle } ?: return
            binding.apply {
                callSimId.text = sim.id.toString()
                callSimId.beVisible()
                callSimImage.beVisible()
                val color = sim.color.adjustForContrast(getProperBackgroundColor())
                callSimId.setTextColor(color.getContrastColor())
                callSimImage.applyColorFilter(color)
            }
        } catch (_: RuntimeException) {
            // SIM disclosure depends on permission and compatible firmware.
        }
    }

    // ---- state ----

    private fun updateState() {
        if (isDestroyed || isFinishing) return
        val primary = CallManager.getPrimaryCall()
        val second = (CallManager.getPhoneState() as? TwoCalls)?.onHold
        val state = CallManager.getState()
        if (presentation.update(primary, second, state)) {
            optionPress.reset()
            dismissCallDialogs()
            if (state != Call.STATE_SELECT_PHONE_ACCOUNT) simPrompted = null
            if (state != Call.STATE_ACTIVE) {
                dtmfTyped = ""
                dtmfMaskUntil = 0L
                binding.callDtmfLabel.beGone()
            }
        }
        if (primary == null || state == null) {
            showCallEnded()
            return
        }
        if (sessionCall !== primary) bindPrimary(primary)
        renderCallerIdentityIfChanged(primary)
        acknowledgeControls()
        maybeAnswerAfterEnd()
        binding.callRemoteHoldLabel.beVisibleIf(CallManager.isRemotelyHeld())
        checkCalledSIMCard(primary)
        when (state) {
            Call.STATE_RINGING -> {
                callDurationHandler.removeCallbacks(updateCallDurationTask)
                callRinging()
            }
            Call.STATE_ACTIVE -> {
                binding.callStatusLabel.text = primary.getCallDuration().coerceAtLeast(0).getFormattedDuration()
                callStarted()
            }
            Call.STATE_HOLDING -> {
                binding.callStatusLabel.text = primary.getCallDuration().coerceAtLeast(0).getFormattedDuration()
                showOngoing()
                callDurationHandler.removeCallbacks(updateCallDurationTask)
                callDurationHandler.postDelayed(updateCallDurationTask, 1000)
            }
            Call.STATE_SELECT_PHONE_ACCOUNT -> {
                binding.callStatusLabel.setText(R.string.port_select_phone_account_status)
                showOngoing()
                showPhoneAccountPicker(primary)
            }
            Call.STATE_CONNECTING, Call.STATE_DIALING -> {
                binding.callStatusLabel.setText(R.string.dialing)
                initOutgoingCallUI()
            }
            else -> {
                binding.callStatusLabel.setText(R.string.port_call_updating)
                showOngoing()
            }
        }
        updateCallOnHoldState(second)
        binding.callManage.beVisibleIf(primary.isConference() && primary.hasCapability(Call.Details.CAPABILITY_MANAGE_CONFERENCE))
        setRowEnabled(binding.callToggleHold, second == null && CallManager.canToggleHold())
        setRowEnabled(binding.callAdd, CallManager.canAddCall())
        setRowEnabled(binding.callSwap, CallManager.canSwap())
        setRowEnabled(binding.callMerge, CallManager.canMerge())
        setRowEnabled(binding.callToggleMicrophone, state == Call.STATE_ACTIVE)
        setRowEnabled(binding.callToggleSpeaker, routeAvailable())
        updateHoldRow(state == Call.STATE_HOLDING)
        updateCallAudioState(CallManager.getCallAudioRoute())
        updateDpadDiamond()
        if (screenDimLevel == SCREEN_BRIGHT) restartDimTimer()
    }

    private fun bindPrimary(call: Call) {
        val continuing = sessionCall != null && !isCallEnded
        sessionCall = call
        isCallEnded = false
        isRingingSilenced = false
        simPrompted = null
        pendingFinish?.let(callDurationHandler::removeCallbacks)
        pendingFinish = null
        callDurationHandler.removeCallbacks(updateCallDurationTask)
        callDurationHandler.removeCallbacks(dtmfMask)
        // Retire pending control state; a conference/swap never hands it to another call.
        controlPending = null
        controlPendingValue = null
        callDurationHandler.removeCallbacks(controlTimeout)
        if (!continuing) {
            screenOffHandler.removeCallbacksAndMessages(null)
            screenOffScheduled = false
        }
        callDuration = call.getCallDuration().coerceAtLeast(0)
        dtmfTyped = ""
        dtmfMaskUntil = 0L
        binding.callDtmfLabel.beGone()
        binding.callStatusLabel.text = ""
        lastCallerKey = null
    }

    private fun renderCallerIdentityIfChanged(call: Call) {
        val next = callerKey(call)
        if (lastCallerKey == next) return
        lastCallerKey = next
        if (!isDestroyed) Glide.with(this).clear(binding.callerAvatar)
        binding.callerAvatar.beGone()
        callContact = getCallerPlaceholder(this, call)
        updateOtherPersonsInfo()
        showOnOuterScreen()
        updateCallContactInfo(call)
    }

    private fun updateCallOnHoldState(secondCall: Call?) {
        // The secondary call is not necessarily held (e.g. an active call while another rings).
        val held = secondCall?.takeIf { it.getStateCompat() == Call.STATE_HOLDING ||
            (isRinging && it.getStateCompat() == Call.STATE_ACTIVE) }
        fun label(call: Call, contact: CallContact) = if (call.getStateCompat() == Call.STATE_HOLDING)
            "${getString(R.string.call_on_hold)}: ${getContactNameOrNumber(contact)}"
            else getString(R.string.port_current_call, getContactNameOrNumber(contact))
        val targetChanged = heldCallerTarget.update(held)
        val key = callerKey(held)
        val state = held?.getStateCompat()
        if (targetChanged || lastHeldKey != key || lastHeldState != state) {
            if (!targetChanged) {
                heldCallerTarget.update(null)
                heldCallerTarget.update(held)
            }
            lastHeldKey = key
            lastHeldState = state
            // Never keep the last caller's text while the new lookup runs.
            binding.onHoldStatusHolder.text = if (held == null) "" else label(held, getCallerPlaceholder(this, held))
            if (held != null) {
                val lookup = heldCallerTarget.generation
                getCallContact(applicationContext, held) { contact ->
                    runOnUiThread {
                        val currentHeld = (CallManager.getPhoneState() as? TwoCalls)?.onHold
                            ?.takeIf { it.getStateCompat() == Call.STATE_HOLDING ||
                                (isRinging && it.getStateCompat() == Call.STATE_ACTIVE) }
                        if (!isDestroyed && !isFinishing && heldCallerTarget.matches(lookup, held, currentHeld) &&
                            callerKey(held) == key) binding.onHoldStatusHolder.text = label(held, contact)
                    }
                }
            }
        }
        binding.apply {
            onHoldStatusHolder.beVisibleIf(held != null)
            // One call: hold and add. Two calls: swap and merge.
            val hasSecondCall = secondCall != null
            callToggleHold.beVisibleIf(!hasSecondCall)
            callAdd.beVisibleIf(!hasSecondCall)
            callSwap.beVisibleIf(hasSecondCall || CallManager.canSwap())
            callMerge.beVisibleIf(hasSecondCall || CallManager.canMerge())
        }
    }

    private fun updateCallContactInfo(call: Call) {
        callerTarget.update(null)
        callerTarget.update(call)
        val request = callerTarget.generation
        val expected = callerKey(call)
        getCallContact(applicationContext, call) { contact ->
            runOnUiThread {
                if (!isCurrentCall(call) || !callerTarget.matches(request, call, sessionCall) ||
                    callerKey(call) != expected) return@runOnUiThread
                callContact = contact
                updateOtherPersonsInfo()
                updateCallerAvatar(contact, call.isConference())
                showOnOuterScreen()
            }
        }
    }

    private fun acceptCall() {
        val call = sessionCall ?: return
        if (!isStillRinging(call)) return
        if (CallManager.acceptRinging(call)) return
        if (CallManager.hasWaitingCall()) toast(R.string.port_waiting_choose_options)
        else toast(R.string.port_call_action_not_available)
    }

    private fun initOutgoingCallUI() {
        enableProximitySensor()
        showOngoing()
        // an outgoing call goes off already while it's dialing, an incoming one once it's answered (callStarted)
        scheduleScreenOff()
    }

    private fun needsWaitingDecision(): Boolean = sessionCall?.let {
        isStillRinging(it) && CallManager.hasWaitingCall() && !CallManager.canAnswerWithoutEnding(it)
    } == true

    private fun callRinging() = binding.apply {
        val anyKey = config.answerWith == ANSWER_WITH_ANY_KEY
        callAcceptLabel.setText(when {
            needsWaitingDecision() -> R.string.port_softkey_options
            anyKey -> R.string.port_answer_any_key
            else -> R.string.port_answer_talk_key
        })
        callDeclineLabel.setText(R.string.port_decline_end_key)
        callDecline.beVisible()
        callDeclineMessageHint.setText(when {
            CallManager.hasWaitingCall() -> R.string.port_call_waiting_actions
            anyKey -> R.string.port_decline_message_hint_menu
            else -> R.string.port_decline_message_hint
        })
        callDeclineMessageHint.beVisibleIf(CallManager.hasWaitingCall() || sessionCall?.let(::canReplyByText) == true)
        incomingCallHolder.beVisible()
        callIncomingLabel.setText(if (CallManager.hasWaitingCall()) R.string.port_call_waiting else R.string.dpad_incoming_call)
        callIncomingLabel.beVisible()
        ongoingCallHolder.beGone()
        callSleepTimerLabel.beGone()
        dtmfTyped = ""
        callDtmfLabel.beGone()
        callSilencedLabel.beVisibleIf(isRingingSilenced)
        showOnOuterScreen()
        updateSoftkeyLabels()
    }

    /** What the physical keys below the screen do in the current session. */
    private fun updateSoftkeyLabels() {
        val bar = binding.callSoftkeys.root
        when {
            isCallEnded -> SoftKeys.setLabels(bar, 0, 0)
            isRinging -> if (needsWaitingDecision())
                SoftKeys.setLabels(bar, R.string.port_softkey_options, R.string.port_softkey_decline)
            else if (config.answerWith == ANSWER_WITH_ANY_KEY) {
                val left = if (CallManager.hasWaitingCall()) R.string.port_softkey_options
                    else if (sessionCall?.let(::canReplyByText) == true) R.string.port_softkey_message else 0
                SoftKeys.setLabels(bar, left, R.string.port_softkey_decline)
            } else SoftKeys.setLabels(bar, R.string.port_softkey_answer, R.string.port_softkey_decline)
            else -> {
                val supported = routes()
                val audioSoftkey = when {
                    !routeAvailable() -> 0
                    CallAudioRoutePolicy.opensPicker(supported, CallManager.getCallAudioRoute()?.route) ->
                        R.string.port_softkey_audio
                    isSpeakerOn -> when (otherAudioRoute(supported)) {
                        CallAudioState.ROUTE_WIRED_HEADSET -> R.string.port_softkey_headset
                        CallAudioState.ROUTE_EARPIECE -> R.string.port_softkey_earpiece
                        else -> 0
                    }
                    CallAudioState.ROUTE_SPEAKER in supported -> R.string.port_softkey_speaker
                    else -> R.string.port_softkey_audio
                }
                SoftKeys.setLabels(bar, if (CallManager.getState() == Call.STATE_SELECT_PHONE_ACCOUNT) 0
                    else R.string.port_softkey_options, audioSoftkey)
            }
        }
    }

    /**
     * The caller on the outside screen of a flip, while it rings or once it's answered (when the phone has one
     * Android can draw on); OuterCallScreen draws it only while the flip is closed.
     */
    private fun showOnOuterScreen() {
        val contact = callContact ?: return
        val state = CallManager.getState()
        val ongoing = state == Call.STATE_ACTIVE || state == Call.STATE_HOLDING
        if (isRinging || ongoing) {
            OuterCallScreen.show(this, contact.name, contact.number, ongoing = !isRinging)
        }
    }

    private fun callStarted() {
        showOnOuterScreen()
        binding.callRecord.beVisibleIf(CallRecorder.isRecording ||
            (config.showRecordButton && CallRecorder.canRecordCalls(this)))
        startAutoRecording()
        enableProximitySensor()
        showOngoing()
        scheduleScreenOff()
        callDurationHandler.removeCallbacks(updateCallDurationTask)
        callDurationHandler.post(updateCallDurationTask)
    }

    private fun showOngoing() = binding.apply {
        incomingCallHolder.beGone()
        callIncomingLabel.beGone()
        ongoingCallHolder.beVisible()
        updateSleepTimerLabel()
        updateSoftkeyLabels()
    }

    private fun showSleepTimerDialog(call: Call) {
        if (!isCurrentCall(call) || call.getStateCompat() !in listOf(Call.STATE_ACTIVE, Call.STATE_HOLDING)) return
        val items = arrayListOf(RadioItem(0, getString(R.string.port_sleep_timer_off)))
        SLEEP_TIMER_MINUTES.forEach { items.add(RadioItem(it, resources.getQuantityString(R.plurals.port_minutes, it, it))) }
        showOwnedRadio(items, -1, R.string.port_sleep_timer) {
            if (isCurrentCall(call) && call.getStateCompat() in listOf(Call.STATE_ACTIVE, Call.STATE_HOLDING)) {
                if (!CallManager.setSleepTimer(call, it as Int)) toast(R.string.port_call_action_not_available)
                updateSleepTimerLabel()
            }
        }
    }

    private fun updateSleepTimerLabel() = binding.callSleepTimerLabel.apply {
        val endsAt = sessionCall?.let { CallManager.sleepTimerEndsAtFor(it) } ?: 0L
        text = if (endsAt > 0) getString(R.string.port_sleep_timer_set,
            android.text.format.DateFormat.getTimeFormat(this@CallActivity).format(java.util.Date(endsAt))) else ""
        beVisibleIf(endsAt > 0 && !isCallEnded && binding.ongoingCallHolder.isVisible())
    }

    @Suppress("DEPRECATION")
    private fun telecomSimCandidates(call: Call): List<PhoneAccountHandle> =
        runCatching {
            call.details.extras?.getParcelableArrayList<PhoneAccountHandle>(Call.AVAILABLE_PHONE_ACCOUNTS)
                .orEmpty().distinct().take(16)
        }.getOrDefault(emptyList())

    private fun showPhoneAccountPicker(call: Call) {
        if (!isScreenResumed || !isCurrentCall(call)) return
        if (callDialog?.isShowing() == true || extraDialog?.isShowing == true) return
        val candidates = telecomSimCandidates(call)
        if (simPrompted === call && simOffered == candidates.toSet()) return
        simDialog?.dismiss()
        simDialog = null
        if (candidates.isEmpty()) return // A later details snapshot may supply Telecom's exact eligible list.
        simPrompted = call
        simOffered = candidates.toSet()
        simDialog = showTelecomSimPicker(candidates, onChosen = { handle ->
            if (isCurrentCall(call) && call.getStateCompat() == Call.STATE_SELECT_PHONE_ACCOUNT &&
                handle in telecomSimCandidates(call)) requestTelecomAction { call.phoneAccountSelected(handle, false) }
            else toast(R.string.port_call_action_not_available)
        }, onCancel = {
            // The platform owns account selection; Back never chooses a fallback account.
        })
        simDialog?.applyOwnedKeypadWindow(this)
        if (simDialog == null) toast(R.string.port_call_action_not_available)
    }

    /** Key/touch End continues to request hangup/decline on the shown Call, not on a later primary. */
    private fun endCall() {
        val call = sessionCall ?: return
        if (isCurrentCall(call)) requestTelecomAction { CallManager.reject() }
    }

    private fun showCallEnded() {
        if (isCallEnded) return
        val ended = sessionCall
        sessionCall = null
        isCallEnded = true
        callerTarget.update(null)
        pendingWaitingEnd = null
        controlPending = null
        controlPendingValue = null
        dismissCallDialogs()
        callDurationHandler.removeCallbacksAndMessages(null)
        OuterCallScreen.hide()
        disableProximitySensor()
        try { audioManager.mode = AudioManager.MODE_NORMAL } catch (_: RuntimeException) { }
        updateSoftkeyLabels()
        dimHandler.removeCallbacksAndMessages(null)
        setScreenDimLevel(SCREEN_BRIGHT)
        disableAllRows()
        binding.apply {
            incomingCallHolder.beGone()
            callIncomingLabel.beGone()
            ongoingCallHolder.beGone()
            holdStatusLabel.beGone()
            onHoldStatusHolder.beGone()
            callDtmfLabel.beGone()
            callSleepTimerLabel.beGone()
            callRemoteHoldLabel.beGone()
        }
        if (ended != null && callDuration > 0) {
            binding.callStatusLabel.text = getString(R.string.port_duration_ended, callDuration.getFormattedDuration())
            val marker = presentation.generation
            val finish = Runnable {
                if (!isDestroyed && isCallEnded && presentation.matches(marker, null, null, null) &&
                    CallManager.getPrimaryCall() == null) finishEndedCallTask()
            }
            pendingFinish = finish
            callDurationHandler.postDelayed(finish, 3_000L)
        } else finishEndedCallTask()
    }

    /** CallActivity is the root of the separate incall task; discard its obsolete transient
     * children on final disconnect only. Never remove a caller's task or a live call screen. */
    private fun finishEndedCallTask() {
        if (CallManager.getPrimaryCall() != null) return
        if (isTaskRoot) finishAndRemoveTask() else finish()
    }

    private val callCallback = object : CallManagerListener {
        override fun onStateChanged() = updateState()
        override fun onAudioStateChanged(audioState: AudioRoute) {
            if (!isDestroyed && !isFinishing && sessionCall != null) updateCallAudioState(audioState)
        }
        override fun onPrimaryCallChanged(call: Call) = updateState()
        override fun onCanAddCallChanged(canAdd: Boolean) = updateState()
        override fun onCallRemoved(call: Call) { maybeAnswerAfterEnd(call) }
    }

    private val updateCallDurationTask = object : Runnable {
        override fun run() {
            val call = sessionCall ?: return
            if (!isCurrentCall(call) || call.getStateCompat() !in listOf(Call.STATE_ACTIVE, Call.STATE_HOLDING)) return
            callDuration = call.getCallDuration().coerceAtLeast(0)
            binding.callStatusLabel.text = callDuration.getFormattedDuration()
            updateSleepTimerLabel()
            callDurationHandler.postDelayed(this, 1000)
        }
    }

    @SuppressLint("NewApi")
    private fun addLockScreenFlags() {
        if (isOreoMr1Plus()) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                    or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }

        try {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            screenOnWakeLock = powerManager.newWakeLock(PowerManager.FULL_WAKE_LOCK, "com.shomer.phone:full_wake_lock")
            screenOnWakeLock!!.acquire(5 * 1000L)
        } catch (e: Exception) {
        }
    }

    private fun enableProximitySensor() {
        if (!config.disableProximitySensor && (proximityWakeLock == null || proximityWakeLock?.isHeld == false)) {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            // keypad phones often have no proximity sensor: the system then may refuse this lock, which closed the
            // call screen; those phones turn the display off by scheduleScreenOff() instead
            if (!powerManager.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
                return
            }
            try {
                proximityWakeLock = powerManager.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "com.shomer.phone:wake_lock")
                proximityWakeLock!!.acquire(60 * MINUTE_SECONDS * 1000L)
                FlipScreenFallback.proximityHeld = true
            } catch (ignored: Exception) {
                proximityWakeLock = null
            }
        }
    }

    private fun disableProximitySensor() {
        if (proximityWakeLock?.isHeld == true) {
            proximityWakeLock!!.release()
        }
        FlipScreenFallback.proximityHeld = false
    }

    private fun disableAllRows() {
        rows.forEach { setRowEnabled(it, enabled = false) }
    }

    /** A disabled row is dimmed and skipped by the arrows. */
    private fun setRowEnabled(row: View, enabled: Boolean) {
        row.isEnabled = enabled
        row.alpha = if (enabled) 1.0f else LOWER_ALPHA
    }
}
