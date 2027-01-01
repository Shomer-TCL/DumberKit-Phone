package com.shomer.phone.activities

import android.content.Intent
import org.fossify.commons.extensions.getProperPrimaryColor
import android.text.style.ForegroundColorSpan
import android.text.SpannableStringBuilder
import android.os.Looper
import android.os.SystemClock
import android.os.Handler
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Telephony.Sms.Intents.SECRET_CODE_ACTION
import android.telephony.TelephonyManager
import android.view.KeyEvent
import android.view.HapticFeedbackConstants
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.shomer.phone.helpers.PhoneContactsIndex
import com.shomer.phone.helpers.PhonePerf
import com.shomer.phone.helpers.PublicWarmLease
import com.shomer.phone.helpers.DialpadLookup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.extensions.checkAppSideloading
import com.shomer.phone.helpers.MessageKeyTarget
import com.shomer.phone.helpers.MessageKeyHandoff
import com.shomer.phone.helpers.publicContactOwner
import com.shomer.phone.helpers.verifyPublicMessageOwner
import com.shomer.phone.helpers.getVisibleContacts
import com.shomer.phone.extensions.privateOwner
import com.shomer.phone.extensions.readShomerPrivateContacts
import com.shomer.phone.extensions.PrivateContactsStatus
import com.shomer.phone.extensions.verifiedShomerContactsPackage
import org.fossify.commons.helpers.PERMISSION_READ_CONTACTS
import org.fossify.commons.helpers.SMT_PRIVATE
import com.shomer.phone.theme.ShomerRecolored
import com.shomer.phone.theme.ShomerFocus
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperTextColor
import com.shomer.phone.extensions.startActivityOnTop
import com.shomer.phone.helpers.OutgoingUiHandoff
import org.fossify.commons.extensions.updateTextColors
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.PERMISSION_READ_CALL_LOG
import org.fossify.commons.helpers.REQUEST_CODE_SET_DEFAULT_DIALER
import org.fossify.commons.helpers.isOreoPlus
import org.fossify.commons.models.contacts.Contact
import com.shomer.phone.R
import com.shomer.phone.extensions.isOwnDefaultDialer
import com.shomer.phone.adapters.ContactsAdapter
import com.shomer.phone.databinding.ActivityDialpadBinding
import com.shomer.phone.dialogs.chooseContactNumber
import com.shomer.phone.dialogs.chooseContactRecipientNumbers
import com.shomer.phone.dialogs.DpadRadioGroupDialog
import com.shomer.phone.extensions.PrivateContactOwner
import com.shomer.phone.helpers.PublicContactOwner
import com.shomer.phone.helpers.ContactNumberChoicePolicy
import com.shomer.phone.helpers.MessageContactVerifier
import com.shomer.phone.helpers.OutgoingDialPolicy
import com.shomer.phone.extensions.areMultipleSIMsAvailable
import com.shomer.phone.extensions.config
import com.shomer.phone.extensions.startAddContactIntent
import com.shomer.phone.extensions.startCallWithConfirmationCheck
import com.shomer.phone.helpers.showStatusBar
import com.shomer.phone.helpers.SpeedDialCode
import com.shomer.phone.helpers.applyOwnedKeypadWindow
import com.shomer.phone.helpers.DIALPAD_TONE_LENGTH_MS
import com.shomer.phone.helpers.CallManager
import com.shomer.phone.helpers.PhoneTaskScreens
import com.shomer.phone.helpers.DialpadOpeningHandoff
import com.shomer.phone.helpers.HomeHoldHandoff
import com.shomer.phone.helpers.toggleRingerVibrate
import com.shomer.phone.extensions.parseTelPrefill
import com.shomer.phone.helpers.DialpadOpeningHold
import com.shomer.phone.helpers.DialpadRecipient
import com.shomer.phone.helpers.DialpadPress
import com.shomer.phone.extensions.chooseContactDialNumber
import java.util.IdentityHashMap
import com.shomer.phone.helpers.SoftKeys
import com.shomer.phone.helpers.OpeningDigitKey
import com.shomer.phone.extensions.startContactDetailsIntent
import com.shomer.phone.helpers.RedialHistory
import com.shomer.phone.helpers.RedialRequest
import com.shomer.phone.helpers.ToneGeneratorHelper
import com.shomer.phone.helpers.dpadPopupMenu
import com.shomer.phone.helpers.focusItem
import com.shomer.phone.helpers.cancelDpadFocusRetry
import com.shomer.phone.models.SpeedDial

/**
 * Dialing with the phone's keypad: the digits type the number (no on-screen dialpad, no keyboard), the contacts
 * whose number or T9 name matches it are listed below. Call (or OK) calls, Back deletes, hold 0 types +.
 */
private const val CURSOR = "|"
private const val CURSOR_BLINK_MS = 530L

class DialpadActivity : SimpleActivity(), ShomerRecolored, MessageKeyTarget {
    override fun onShomerLookChanged() {
        updateColors()
        showNumber()
    }


    private val binding by viewBinding(ActivityDialpadBinding::inflate)

    private var number = ""
    private var addCallSession = false
    private var independentEntry = false
    private var homeShortcutDialog: android.app.Dialog? = null
    private var entryGeneration = 0L
    private var draftRevision = 0L
    private val localComposition = OutgoingDialPolicy.LocalComposition()
    private val redial = RedialRequest()
    private val openingHold = DialpadOpeningHold()
    private val dialHold = DialpadPress()
    private val confirmPress = DialpadPress()
    private var dialToneKey: OpeningDigitKey? = null

    private enum class ConfirmAction { Activate, Call, Menu }
    private data class ConfirmTarget(
        val action: ConfirmAction, val number: String, val recipient: DialpadRecipient?,
        val activityFocus: android.view.View?
    )
    private var confirmTarget: ConfirmTarget? = null
    private var pendingPublicAction: Any? = null
    private data class Suggestion(val contact: Contact, val recipient: DialpadRecipient)
    private data class FocusedTarget(val suggestion: Suggestion?)
    private data class MessageSelection(
        val typed: String, val draft: Long, val raw: Boolean, val recipient: DialpadRecipient?,
        val generation: Long, val publicOwner: PublicContactOwner?, val publicProof: PhoneContactsIndex.ActionRawProof?,
        val privateOwner: PrivateContactOwner?, val companion: String?
    )
    private class MessageAction(val selection: MessageSelection, var deadline: Long, var choosing: Boolean = false) {
        var chooser: DpadRadioGroupDialog? = null
    }
    private val messageHandoff = MessageKeyHandoff<MessageSelection>()
    private var messageAction: MessageAction? = null
    private val messageHandler = Handler(Looper.getMainLooper())
    private val expireMessageHandoff = Runnable { messageHandoff.expire(SystemClock.uptimeMillis()) }
    private val expireMessageAction = Runnable { cancelMessageAction() }

    private fun resetMessageHandoff() {
        messageHandoff.reset()
        messageHandler.removeCallbacks(expireMessageHandoff)
    }
    private fun cancelMessageAction() {
        val old = messageAction
        messageAction = null
        messageHandler.removeCallbacks(expireMessageAction)
        old?.chooser?.dismiss()
    }
    private fun armMessageDeadline(action: MessageAction, age: Long) {
        action.deadline = SystemClock.uptimeMillis() + age
        messageHandler.removeCallbacks(expireMessageAction)
        messageHandler.postDelayed(expireMessageAction, age + 1)
    }
    private data class ResumeContactFocus(val typed: String, val draft: Long, val generation: Long, val recipient: DialpadRecipient)
    private var resumeContactFocus: ResumeContactFocus? = null
    private var shownGeneration: Long? = null
    // RecyclerView may move focus to the number input when a row disappears. That is
    // not a user selecting the typed digits; do not silently call/text them.
    private var rawFocusNeedsUser = false

    // A selected row owns keyboard focus until intentional navigation/typing. During
    // a projection replacement the unadorned root is the fallback, never the number.
    private fun holdRowFocus() {
        if (rawFocusNeedsUser && !binding.dialpadNumber.isFocusable && binding.root.isFocusable) return
        rawFocusNeedsUser = true
        binding.root.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        binding.root.isFocusable = true
        binding.dialpadNumber.isFocusable = false
        showNumber()
    }

    private fun allowDialFieldFocus() {
        rawFocusNeedsUser = false
        binding.dialpadNumber.isFocusable = true
        // Moving off a parked root is explicit; avoid automatic focus search selecting a new row.
        if (binding.root.isFocused) binding.dialpadNumber.requestFocus()
        binding.root.isFocusable = false
        showNumber()
    }
    private var shownContacts = IdentityHashMap<Contact, Boolean>()
    private var contactsSnapshot: PhoneContactsIndex.Snapshot? = null
    private var publicOnly = false
    private var publicLease: PublicWarmLease? = null
    private val publicLeaseHandler = Handler(Looper.getMainLooper())
    private val expirePublicLease = object : Runnable {
        override fun run() {
            if (!clearExpiredProvisional() && publicOnly) {
                // Handler uptime and elapsed realtime can round differently. Never lose
                // the expiry timer if the first message ran just before its deadline.
                val remaining = (publicLease?.expiresAt ?: 0L) - SystemClock.elapsedRealtime()
                publicLeaseHandler.postDelayed(this, remaining.coerceAtLeast(1L))
            }
        }
    }

    private fun clearPublicLease() {
        publicLeaseHandler.removeCallbacks(expirePublicLease)
        publicLease = null
        publicOnly = false
    }

    /** Every query, publication and action independently rejects expired proof,
     * even if a blocked provider flight or a sleeping main loop delayed the timer. */
    private fun clearExpiredProvisional(): Boolean {
        if (!publicOnly) return false
        if (publicLease?.active(SystemClock.elapsedRealtime(), PhoneContactsIndex.currentGeneration()) == true) return false
        clearPublicLease()
        contactsSnapshot = null
        lastLookup = null
        suggestionJob?.cancel()
        ++suggestionGeneration
        clearSuggestionsAndDetach()
        PhonePerf.record("dialpad_warm_expired")
        return true
    }

    private var lastLookup: DialpadLookup.Result<PhoneContactsIndex.Entry>? = null
    private val contactsChanged: (PhoneContactsIndex.Change) -> Unit = { change ->
        messageAction?.let { action ->
            if (action.selection.recipient != null &&
                !PhoneContactsIndex.isPolicyCurrent(this, action.selection.generation)) cancelMessageAction()
        }
        contactsSnapshot = (change as? PhoneContactsIndex.Change.ProjectionReplaced)?.snapshot
            ?.takeIf { lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        clearPublicLease()
        lastLookup = null
        suggestionJob?.cancel()
        ++suggestionGeneration
        clearSuggestionsAndDetach()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            when (change) {
                PhoneContactsIndex.Change.SourceInvalidated -> loadContacts()
                is PhoneContactsIndex.Change.ProjectionReplaced -> updateSuggestions(number)
            }
        }
    }
    private val publicContactsReady: (PhoneContactsIndex.WarmPublic) -> Unit = { warm ->
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            PhoneContactsIndex.isCurrent(this, warm.snapshot) &&
            (contactsSnapshot == null || publicOnly)) {
            clearPublicLease()
            contactsSnapshot = warm.snapshot
            publicLease = warm.lease
            publicOnly = true
            lastLookup = null
            PhonePerf.record("dialpad_warm_public")
            publicLeaseHandler.postDelayed(expirePublicLease,
                (warm.lease.expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
            updateSuggestions(number)
        }
    }
    private var suggestionJob: Job? = null
    private var suggestionGeneration = 0L
    private var shownSuggestions = ""
    private var contactLoadGeneration = 0L
    private var speedDialValues = ArrayList<SpeedDial>()
    private var toneGeneratorHelper: ToneGeneratorHelper? = null
    private var backLongPressed = false
    private val outgoingUiHandoff = OutgoingUiHandoff()
    private val callStarted get() = outgoingUiHandoff.owns(draftRevision)
    private val outgoingUiHandler = Handler(Looper.getMainLooper())
    private var outgoingRecoveryAt = 0L
    private var outgoingRecoveryChecks = 0
    private var outgoingRecoveryOpened = false
    private var outgoingRecoveryHinted = false
    private val awaitCallScreen = object : Runnable {
        override fun run() {
            if (!callStarted || isFinishing || isDestroyed ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
            if (!recoverSubmittedCall()) return
            // One bounded period of automatic checks, not a service/persistent
            // poll. A later focus/entry or explicit key can check again.
            if (++outgoingRecoveryChecks < 10) outgoingUiHandler.postDelayed(this, 2_000L)
        }
    }

    private fun clearOutgoingUiHandoff() {
        outgoingUiHandoff.clear()
        outgoingUiHandler.removeCallbacks(awaitCallScreen)
        outgoingRecoveryAt = 0L
        outgoingRecoveryChecks = 0
        outgoingRecoveryOpened = false
        outgoingRecoveryHinted = false
    }

    /** Return true while placement remains accepted but the real screen has
     * not covered us. Unknown/active Telecom state never permits a retry. */
    private fun recoverSubmittedCall(): Boolean {
        if (!callStarted) return false
        if (SystemClock.elapsedRealtime() < outgoingRecoveryAt) return true
        val resumed = hasWindowFocus() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        if (CallManager.hasActiveCall()) {
            if (resumed && !outgoingRecoveryOpened) {
                outgoingRecoveryOpened = true
                runCatching { startActivity(CallActivity.getStartIntent(this)) }
            }
        } else {
            val inCall = runCatching {
                getSystemService(android.telecom.TelecomManager::class.java)?.isInCall
            }.getOrNull()
            if (inCall == false) {
                clearOutgoingUiHandoff()
                return false
            }
        }
        if (resumed && outgoingRecoveryChecks >= 9 && !outgoingRecoveryHinted) {
            outgoingRecoveryHinted = true
            toast(R.string.port_call_handoff_wait)
        }
        return true
    }

    private fun recoverOnReturn() {
        if (callStarted && SystemClock.elapsedRealtime() >= outgoingRecoveryAt) {
            outgoingUiHandler.removeCallbacks(awaitCallScreen)
            outgoingUiHandler.post(awaitCallScreen)
        }
    }
    private val cursorHandler = Handler(Looper.getMainLooper())
    private var cursorShown = true
    private var shownDialSoftkey = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        setupEdgeToEdge(padTopSystem = listOf(binding.dialpadHolder), moveBottomSystem = listOf(binding.dialpadSoftkeys.root))

        if (checkAppSideloading()) {
            return
        }

        speedDialValues = config.getSpeedDialValues()
        toneGeneratorHelper = ToneGeneratorHelper(this, DIALPAD_TONE_LENGTH_MS)

        // The number uses a flat underline; the parking root never paints a focus card.
        ShomerFocus.keepOwn(binding.dialpadNumber)
        ShomerFocus.keepOwn(binding.root)
        // the typed number holds the focus, ↓ moves into the matching contacts
        binding.dialpadNumber.requestFocusFromTouch()
        // Never animate a removed contact label across an invalidation.
        binding.dialpadList.itemAnimator = null
        // the cursor shows only while the keys type into the number
        binding.dialpadNumber.setOnFocusChangeListener { _, _ -> showNumber() }
        addCallSession = savedInstanceState?.getBoolean(STATE_ADD_CALL)
            ?: (intent.flags and Intent.FLAG_ACTIVITY_NO_HISTORY != 0 && CallManager.hasActiveCall())
        // A fresh ordinary keypad owns only its new entry; old ordinary copies must not contribute digits.
        // An add-call keypad is deliberately transient and does not consume an ordinary keypad.
        if (!addCallSession) closePreviousKeypads()
        if (savedInstanceState == null) {
            if (!addCallSession) {
                independentEntry = canReorderDialpad(this) && PhoneTaskScreens.consumeStandalone(this, intent)
                PhoneTaskScreens.primaryEntered(this, retireKeypads = false)
            }
            applyDialEntry()
        } else {
            // Retention is same-process, same-screen configuration change only: no persisted number
            // and no replay of either a stale intent prefill or a held-key gesture after process death.
            @Suppress("DEPRECATION")
            number = (lastCustomNonConfigurationInstance as? String).orEmpty()
            independentEntry = savedInstanceState.getBoolean(STATE_INDEPENDENT_ENTRY)
        }

        showNumber()
        binding.root.viewTreeObserver.addOnGlobalFocusChangeListener { previous, current ->
            if (previous !== current) {
                cancelConfirmationKey()
                if (current != null && binding.dialpadList.findContainingItemView(current) != null) {
                    // A row focus (including an automatic RecyclerView restore)
                    // owns the selection. A later automatic transfer to the typed
                    // field never grants raw recipient authority.
                    holdRowFocus()
                }
            }
        }

    }

    @Suppress("DEPRECATION")
    override fun onRetainCustomNonConfigurationInstance(): Any = number

    override fun onSaveInstanceState(outState: Bundle) {
        // Only session type is saved. Number text never survives actual process death.
        outState.putBoolean(STATE_ADD_CALL, addCallSession)
        outState.putBoolean(STATE_INDEPENDENT_ENTRY, independentEntry)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        resetMessageHandoff()
        updateColors()
        restartCursorBlink()
        // speed dials changed in the settings while the dialer stayed open count right away
        speedDialValues = config.getSpeedDialValues()
        PhoneContactsIndex.addListener(contactsChanged)
        PhoneContactsIndex.addPublicListener(publicContactsReady)
        PhoneContactsIndex.prepare(this)
        clearPublicLease()
        val warm = PhoneContactsIndex.recentPublicDialpadSnapshot(this)
        contactsSnapshot = warm?.snapshot
        publicLease = warm?.lease
        publicOnly = warm != null
        lastLookup = null
        // The no-display Messages trampoline and the call/number dialogs can
        // pause and resume us without leaving this screen. Keep a visible exact
        // public projection only if the new warm lease proves it; private or
        // expired rows are cleared until their fresh full projection arrives.
        if (shownContacts.isNotEmpty() && (warm == null || shownGeneration != warm.snapshot.generation ||
                shownContacts.any { (contact, companion) -> companion || contact.isPrivate() })) {
            clearSuggestionsAndDetach()
        }
        if (warm != null) {
            PhonePerf.record("dialpad_warm_public")
            publicLeaseHandler.postDelayed(expirePublicLease,
                (warm.lease.expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
        }
        loadContacts()
        updateSuggestions(number)
        recoverOnReturn()
    }

    private fun updateColors() {
        val textColor = getProperTextColor()
        binding.dialpadHolder.setBackgroundColor(getProperBackgroundColor())
        updateTextColors(binding.dialpadHolder)
        listOf(binding.dialpadNumber, binding.dialpadName).forEach { it.setTextColor(textColor) }
        updateNumberUnderline()
        showStatusBar(getProperBackgroundColor())
    }

    override fun onStop() {
        resetMessageHandoff()
        cancelMessageAction()
        resumeContactFocus = null
        allowDialFieldFocus()
        PhoneContactsIndex.removeListener(contactsChanged)
        PhoneContactsIndex.removePublicListener(publicContactsReady)
        clearPublicLease()
        clearSuggestionsAndDetach()
        outgoingUiHandler.removeCallbacks(awaitCallScreen)
        super.onStop()
        allowDialFieldFocus()
        homeShortcutDialog?.dismiss()
        homeShortcutDialog = null
        // Restore the ordinary keypad behavior: leaving the screen never carries half a number
        // into the next entry. A same-screen configuration recreation is not a new entry.
        if (!isChangingConfigurations) {
            number = ""
            // onPause already canceled/fenced input and redial. Do not advance draftRevision:
            // an accepted call's exact submission callback may still finish this stopped keypad.
            // No blinking cursor or contact work is restarted while stopped.
            showNumber()
            if (callStarted) finish()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        cancelKeysAndTone()
        redial.invalidate()
        setIntent(intent)
        if (!addCallSession) {
            closePreviousKeypads()
            independentEntry = canReorderDialpad(this) && PhoneTaskScreens.consumeStandalone(this, intent)
            PhoneTaskScreens.primaryEntered(this, retireKeypads = false)
        }
        applyDialEntry()
        numberChanged()
    }

    private fun closePreviousKeypads() {
        for (previous in PhoneTaskScreens.previous(this).filterIsInstance<DialpadActivity>().asReversed()) {
            previous.retireAbandonedKeypad()
        }
    }

    /** A new ordinary entry must not resurrect an old keypad on Back. Never retire a
     * transient add-call screen or a submitted outgoing call's UI handoff. */
    internal fun retireAbandonedKeypad() {
        if (addCallSession || callStarted || isFinishing || isDestroyed) return
        cancelKeysAndTone()
        finish()
    }

    private fun applyDialEntry() {
        resetMessageHandoff()
        cancelMessageAction()
        resumeContactFocus = null
        allowDialFieldFocus()
        val generation = ++entryGeneration
        draftRevision++
        clearOutgoingUiHandoff()
        localComposition.reset()
        homeShortcutDialog?.dismiss()
        homeShortcutDialog = null
        val action = intent.action
        val data = intent.data
        val homeDigit = HomeHoldHandoff.shared.claim(
            intent.getStringExtra(HomeHoldHandoff.EXTRA_TOKEN), SystemClock.uptimeMillis()
        )
        intent.removeExtra(HomeHoldHandoff.EXTRA_TOKEN)
        val publicDial = action == Intent.ACTION_DIAL || action == Intent.ACTION_VIEW
        val parsed = if (publicDial) parseTelPrefill(data) else null
        if (publicDial && data != null && parsed == null) toast(R.string.port_invalid_dial_number)
        val requested = homeDigit?.toString() ?: parsed?.dial
        val opening = DialpadOpeningHandoff.shared.claim(
            intent.getStringExtra(DialpadOpeningHandoff.EXTRA_TOKEN), requested.orEmpty(), SystemClock.uptimeMillis()
        )
        intent.removeExtra(DialpadOpeningHandoff.EXTRA_TOKEN)

        // Every genuine entry replaces the old text. A blank or invalid preview is empty.
        // Use assignment, not setNumber: external prefills must never run locally typed codes.
        number = requested.orEmpty()
        openingHold.arm(opening)
        if (homeDigit != null) {
            binding.root.post {
                if (isFinishing || isDestroyed || number != requested || entryGeneration != generation) return@post
                holdSpeedDial()
            }
        }
    }

    // ---- keys ----

    /**
     * OK on a suggested contact opens that contact (the green key calls it). Caught here, before the row,
     * because the row would otherwise take OK as its click, which calls.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val key = OpeningDigitKey.from(event)
        val fresh = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        if (fresh) {
            if (callStarted && event.keyCode != KeyEvent.KEYCODE_BACK) recoverSubmittedCall()
            pendingPublicAction = null
            resetMessageHandoff()
            cancelMessageAction()
            resumeContactFocus = null
            binding.root.cancelDpadFocusRetry()
            cancelConfirmationKey()
            dialHold.cancel()
        }
        val active = hasWindowFocus() && !isFinishing && !isDestroyed
        val now = SystemClock.uptimeMillis()
        when (openingHold.onKey(
            key, event.action, event.repeatCount, event.isCanceled, event.eventTime,
            now, ViewConfiguration.getLongPressTimeout().toLong(), number, active
        )) {
            DialpadOpeningHold.Decision.COMMIT_HOLD -> {
                handleDigitHold(event.keyCode)
                return true
            }
            DialpadOpeningHold.Decision.CONSUME -> return true
            DialpadOpeningHold.Decision.PASS -> Unit
        }
        val action = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> ConfirmAction.Activate
            KeyEvent.KEYCODE_CALL, KeyEvent.KEYCODE_SOFT_RIGHT -> ConfirmAction.Call
            KeyEvent.KEYCODE_MENU -> ConfirmAction.Menu
            else -> null
        }
        if (action != null) {
            val focused = focusedTarget()
            val target = focused?.let { ConfirmTarget(action, number, it.suggestion?.recipient, currentFocus) }
            if (fresh && active && !event.isCanceled && target != null) {
                confirmTarget = target
                confirmPress.begin(key, event.eventTime, number, physicalOnly = false)
            } else if (event.action == KeyEvent.ACTION_UP && confirmPress.owns(key)) {
                val commit = target != null && confirmTarget == target && confirmPress.release(
                    key, event.eventTime, now, number, active, event.isCanceled, minimumAge = 0L
                )
                cancelConfirmationKey()
                if (commit) when (action) {
                    ConfirmAction.Activate -> focused?.suggestion?.let(::openSuggestion) ?: initCall()
                    ConfirmAction.Call -> callOrReturn(focused?.suggestion)
                    ConfirmAction.Menu -> showMenu()
                }
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun cancelConfirmationKey() {
        confirmTarget = null
        confirmPress.cancel()
    }

    private fun callOrReturn(suggestion: Suggestion?) {
        if (callStarted) return
        pendingPublicAction = null
        if (suggestion != null) {
            callSuggestion(suggestion)
        } else if (number.isEmpty() && CallManager.hasActiveCall()) {
            startActivity(CallActivity.getStartIntent(this))
        } else {
            initCall()
        }
    }

    // Physical Flip 2 Back doubles as Delete and needs matching DOWN/UP and hold tracking.
    @android.annotation.SuppressLint("GestureBackNavigation")
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val char = dialChar(keyCode)
        if (char != null) {
            if (event.repeatCount == 0 && !event.isCanceled && hasWindowFocus()) {
                val expected = number + char
                val key = OpeningDigitKey.from(event)
                type(char, localKeyDown = event.deviceId >= 0)
                if (number == expected) {
                    dialHold.begin(key, event.eventTime, expected)
                    if (config.dialpadVibration) binding.dialpadNumber.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    dialToneKey = key
                    startTone(char)
                }
            }
            return true
        }

        when (keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DEL -> {
                if (event.repeatCount == 0) {
                    backLongPressed = false
                    event.startTracking()
                }
                return true
            }

            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (binding.dialpadNumber.isFocused || binding.root.isFocused) {
                    if (shownSuggestions == number) {
                        // A keypad click can precede RecyclerView's first layout. Save
                        // the actual first authorized row, not its changing ordinal.
                        val first = (binding.dialpadList.adapter as? ContactsAdapter)?.contacts?.firstOrNull()
                            ?.let(::suggestionFor)
                        if (first != null) {
                            resumeContactFocus = ResumeContactFocus(number, draftRevision,
                                PhoneContactsIndex.currentGeneration(), first.recipient)
                            holdRowFocus()
                            binding.dialpadList.focusItem(0)
                        }
                    }
                    return true
                }
            }

            KeyEvent.KEYCODE_DPAD_UP -> {
                val list = binding.dialpadList
                val focused = currentFocus
                val row = focused?.let { list.findContainingItemView(it) }
                if (row != null && list.getChildAdapterPosition(row) == 0) {
                    allowDialFieldFocus()
                    binding.dialpadNumber.requestFocus()
                    return true
                }
                if ((binding.dialpadNumber.isFocused || binding.root.isFocused) && rawFocusNeedsUser) {
                    // An explicit up press also lets the user select the typed field
                    // after a formerly selected row has disappeared.
                    allowDialFieldFocus()
                    binding.dialpadNumber.requestFocus()
                    return true
                }
            }

            KeyEvent.KEYCODE_MENU -> return true
        }

        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_DEL) {
            backLongPressed = true
            setNumber("")
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    private fun handleDigitHold(keyCode: Int): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_0 -> {
                // hold 0: + for international numbers, unless it ends a two-digit speed dial code (10, 20 ... 90)
                stopTone()
                if (!holdSpeedDial() && number.endsWith("0")) setNumber(number.dropLast(1) + "+")
            }

            KeyEvent.KEYCODE_STAR -> {
                stopTone()
                if (number.endsWith("*")) setNumber(number.dropLast(1) + ",")
            }

            KeyEvent.KEYCODE_POUND -> {
                stopTone()
                if (number == "#") {
                    setNumber("")
                    toggleVibrate()
                } else if (number.endsWith("#")) {
                    setNumber(number.dropLast(1) + ";")
                }
            }

            in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> {
                stopTone()
                // hold 1 alone: voicemail; hold a digit alone: that slot; one typed digit, then hold one: the two-digit slot
                holdSpeedDial()
            }

            else -> return false
        }
        return true
    }

    @android.annotation.SuppressLint("GestureBackNavigation")
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (dialChar(keyCode) != null) {
            val key = OpeningDigitKey.from(event)
            if (dialToneKey == key) {
                stopTone()
                dialToneKey = null
            }
            if (dialHold.release(key, event.eventTime, SystemClock.uptimeMillis(), number,
                    hasWindowFocus() && !isFinishing && !isDestroyed, event.isCanceled,
                    ViewConfiguration.getLongPressTimeout().toLong())) {
                handleDigitHold(keyCode)
            }
            return true
        }

        when (keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DEL -> {
                if (event.isTracking && !event.isCanceled && !backLongPressed) {
                    if (number.isEmpty() || (callStarted && keyCode == KeyEvent.KEYCODE_BACK)) {
                        // Explicit Back can leave the accepted call safely;
                        // it does not cancel or repeat Telecom placement.
                        // A process-dead Main record may still be below this standalone keypad.
                        // Do not surface it; only background a confirmed own Main-rooted task.
                        if (independentEntry && !addCallSession && !callStarted && canReorderDialpad(this) &&
                            PhoneTaskScreens.ownMainRoot(this)) moveTaskToBack(true)
                        finish()
                    } else {
                        setNumber(number.dropLast(1))
                    }
                }
                return true
            }

            // opened on key up: a popup opened on key down gets the key up and stops reacting to keys
            KeyEvent.KEYCODE_MENU -> {
                if (!event.isCanceled) {
                    showMenu()
                }
                return true
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun dialChar(keyCode: Int): Char? = when (keyCode) {
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> '0' + (keyCode - KeyEvent.KEYCODE_0)
        KeyEvent.KEYCODE_STAR -> '*'
        KeyEvent.KEYCODE_POUND -> '#'
        KeyEvent.KEYCODE_PLUS -> '+'
        else -> null
    }

    private fun type(char: Char, localKeyDown: Boolean = false) {
        if (number.length < 128) setNumber(number + char, localKeyDown)
    }

    private fun setNumber(newNumber: String, localKeyDown: Boolean = false) {
        if (callStarted) return
        openingHold.cancel()
        redial.invalidate()
        val keypadOnly = localComposition.replace(number, localKeyDown)
        resetMessageHandoff()
        cancelMessageAction()
        resumeContactFocus = null
        allowDialFieldFocus()
        draftRevision++
        number = newNumber
        if (keypadOnly && runLocallyTypedCode(newNumber)) return
        numberChanged()
    }

    private fun startTone(char: Char) {
        if (config.dialpadBeeps) {
            toneGeneratorHelper?.startTone(char)
        }
    }

    private fun stopTone() {
        if (config.dialpadBeeps) {
            toneGeneratorHelper?.stopTone()
        }
    }

    // ---- menu ----

    /** Distinguish typed-number focus from a suggestion that cannot safely be resolved. */
    private fun focusedTarget(): FocusedTarget? {
        val list = binding.dialpadList
        val row = currentFocus?.let(list::findContainingItemView) ?: return if (binding.dialpadNumber.isFocused && !rawFocusNeedsUser) FocusedTarget(null) else null
        // Adapter indices can already refer to new data before the old row is rebound.
        if (shownSuggestions != number || list.hasPendingAdapterUpdates()) return null
        val contact = (list.adapter as? ContactsAdapter)?.contacts
            ?.getOrNull(list.getChildAdapterPosition(row)) ?: return null
        return suggestionFor(contact)?.let { FocusedTarget(it) }
    }

    private fun suggestionFor(contact: Contact): Suggestion? {
        if (clearExpiredProvisional()) return null
        if (!PhoneContactsIndex.isCurrent(this, contactsSnapshot)) return null
        val privateProvider = shownContacts[contact] ?: return null
        return Suggestion(contact, recipientOf(contact, privateProvider))
    }

    private fun recipientOf(contact: Contact, privateProvider: Boolean) = DialpadRecipient(
        privateProvider, contact.source, contact.rawId, contact.contactId, contact.getNameToDisplay(),
        contact.phoneNumbers.map { DialpadRecipient.Number(it.value, it.normalizedNumber, it.type, it.label) }
    )

    private fun isCurrent(suggestion: Suggestion, typed: String): Boolean {
        if (isFinishing || isDestroyed || number != typed || shownSuggestions != typed) return false
        return (binding.dialpadList.adapter as? ContactsAdapter)?.contacts?.any {
            suggestionFor(it)?.recipient == suggestion.recipient
        } == true
    }

    private fun openSuggestion(suggestion: Suggestion) {
        pendingPublicAction = null
        val typed = number
        if (!isCurrent(suggestion, typed)) return
        startContactDetailsIntent(suggestion.contact, privateProvider = suggestion.recipient.privateProvider) {
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && isCurrent(suggestion, typed)
        }
    }

    private fun callSuggestion(suggestion: Suggestion) {
        if (callStarted) return
        val typed = number
        if (!isCurrent(suggestion, typed)) return
        chooseContactDialNumber(suggestion.contact) { destination ->
            withVerifiedPublicSuggestion(suggestion, typed) {
                startCallWithConfirmationCheck(destination, suggestion.recipient.name, onCallIntentLaunched = submittedCallback())
            }
        }
    }

    /** A public row obtained from the fast retained index is only a suggestion.
     * Recheck the selected raw identity/version and exact numbers before dispatch,
     * including ordinary Call, SIM selection and menu SMS. Typed digits and the
     * existing private-provider behavior stay on their own paths. */
    private fun withVerifiedPublicSuggestion(suggestion: Suggestion?, typed: String, action: () -> Unit) {
        pendingPublicAction = null
        if (suggestion == null) { action(); return }
        if (!isCurrent(suggestion, typed)) return
        if (suggestion.recipient.privateProvider || suggestion.contact.isPrivate()) { action(); return }
        val owner = suggestion.contact.publicContactOwner()
        val indexed = PhoneContactsIndex.currentPublicRawProof(this, owner)
        val generation = PhoneContactsIndex.currentGeneration()
        val draft = draftRevision
        val entry = entryGeneration
        val ignored = config.ignoredContactSources.toSet()
        val deadline = SystemClock.elapsedRealtime() + 3_000L
        val token = Any()
        pendingPublicAction = token
        val app = applicationContext
        MessageContactVerifier.verify({
            PhoneContactsIndex.regionMatchesCurrent(app) && app.verifyPublicMessageOwner(owner, ignored, indexed)
        }) { valid ->
            if (pendingPublicAction !== token) return@verify
            pendingPublicAction = null
            if (SystemClock.elapsedRealtime() > deadline || draftRevision != draft || entryGeneration != entry ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !hasWindowFocus() ||
                !PhoneContactsIndex.isPolicyCurrent(this, generation) || !isCurrent(suggestion, typed)) return@verify
            if (!valid) {
                PhoneContactsIndex.invalidateIfCurrent(generation)
                toast(R.string.phone_public_contact_changed)
            } else action()
        }
    }

    /** The number to use: the contact's (asking when it has several), or the typed one without a contact. */
    private fun chooseTargetNumber(contact: Contact?, typed: String, smsOnly: Boolean, action: (String) -> Unit) {
        if (contact != null) {
            chooseContactNumber(contact, typed = typed, smsOnly = smsOnly, action = action)
            return
        }
        val allowed = OutgoingDialPolicy.parse(typed)?.takeUnless {
            smsOnly && (it.postDial.isNotEmpty() || it.network.any { digit -> digit == '*' || digit == '#' })
        }
        if (allowed == null) toast(R.string.port_phone_no_action_number) else action(allowed.dial)
    }

    /** Capture the selected row before any window teardown. Only explicit number-field
     * focus authorizes a raw destination; an unresolved or disappeared row is not raw. */
    private fun messageSelection(): MessageSelection {
        val raw = binding.dialpadNumber.isFocused && !rawFocusNeedsUser
        val suggestion = if (raw) null else focusedTarget()?.suggestion
        val contact = suggestion?.contact
        val companion = if (suggestion?.recipient?.privateProvider == true) verifiedShomerContactsPackage() else null
        val publicOwner = contact?.takeIf { !it.isPrivate() && suggestion?.recipient?.privateProvider != true }?.publicContactOwner()
        val proof = publicOwner?.let { PhoneContactsIndex.currentPublicRawProof(this, it) }
        return MessageSelection(number, draftRevision, raw, suggestion?.recipient, PhoneContactsIndex.currentGeneration(),
            publicOwner, proof, contact?.takeIf { publicOwner == null }?.privateOwner(), companion)
    }

    private fun rememberMessageDeparture() {
        if (isFinishing || isDestroyed) return
        val selected = messageSelection()
        messageHandoff.remember(selected, SystemClock.uptimeMillis())
        // Focus restoration is independent of the one-shot Messages handoff ticket.
        selected.recipient?.let {
            resumeContactFocus = ResumeContactFocus(selected.typed, selected.draft, selected.generation, it)
        }
        messageHandler.removeCallbacks(expireMessageHandoff)
        messageHandler.postDelayed(expireMessageHandoff, 5_001L)
    }

    private fun messageActionCurrent(action: MessageAction): Boolean {
        val source = action.selection
        return messageAction === action && !isFinishing && !isDestroyed && source.draft == draftRevision &&
            source.typed == number && SystemClock.uptimeMillis() <= action.deadline &&
            (source.recipient == null || (hasPermission(PERMISSION_READ_CONTACTS) &&
                PhoneContactsIndex.isPolicyCurrent(this, source.generation) &&
                (source.companion == null || verifiedShomerContactsPackage() == source.companion)))
    }

    /** Claim synchronously in the protected ordered broadcast, before the one-second
     * Messages deadline. Source verification is performed off the UI thread. */
    override fun onMessageKey(): Boolean {
        if (callStarted) return true
        pendingPublicAction = null
        if (messageAction != null) return true
        val active = if (hasWindowFocus() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) messageSelection() else null
        val source = messageHandoff.claim(active, SystemClock.uptimeMillis()) ?: return true
        messageHandler.removeCallbacks(expireMessageHandoff)
        if (source.raw && source.typed.isBlank()) return false
        if (!source.raw && source.recipient == null) return true
        val action = MessageAction(source, 0L)
        messageAction = action
        armMessageDeadline(action, 3_000L)
        if (!messageActionCurrent(action)) { cancelMessageAction(); return true }
        if (source.raw) {
            chooseTargetNumber(null, source.typed, smsOnly = true) { destination ->
                if (messageActionCurrent(action)) {
                    cancelMessageAction()
                    openSmsFromKeypad(destination)
                }
            }
            cancelMessageAction()
        } else {
            verifyMessageContact(action) {
                val recipient = source.recipient ?: return@verifyMessageContact
                val validNumbers = recipient.numbers.mapNotNull {
                    ContactNumberChoicePolicy.resolve(it.value, it.normalized, smsOnly = true)
                }.distinct()
                if (validNumbers.size == 1) {
                    // Already freshly verified the exact single choice; no second provider read.
                    cancelMessageAction()
                    openSmsFromKeypad(validNumbers.single())
                    return@verifyMessageContact
                }
                action.choosing = true
                armMessageDeadline(action, 60_000L)
                action.chooser = chooseContactRecipientNumbers(recipient.numbers, source.typed, smsOnly = true,
                    onCancel = {
                        if (messageAction === action) {
                            // The dialog temporarily owns window focus. A query
                            // refresh may already have consumed the old focus
                            // handoff while its window was in front; re-arm only
                            // the still-authorized exact original recipient.
                            if (messageActionCurrent(action)) {
                                resumeContactFocus = ResumeContactFocus(source.typed, source.draft,
                                    source.generation, recipient)
                            }
                            cancelMessageAction()
                            binding.root.post {
                                if (hasWindowFocus() && resumeContactFocus != null &&
                                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) updateSuggestions(number)
                            }
                        }
                    }) { destination ->
                    if (!messageActionCurrent(action) || destination !in validNumbers) {
                        if (messageAction === action) cancelMessageAction()
                        return@chooseContactRecipientNumbers
                    }
                    action.chooser = null
                    // The user can keep the chooser open while contact data or sharing changes.
                    action.choosing = false
                    armMessageDeadline(action, 3_000L)
                    verifyMessageContact(action) {
                        cancelMessageAction()
                        openSmsFromKeypad(destination)
                    }
                }
            }
        }
        return true
    }

    /** Keep this visible activity as the origin while Android's default SMS
     * app resolves its recipient-only route. Commons unconditionally adds
     * NEW_TASK, which gives a NoDisplay external entry its own empty task;
     * that extra task can expose the launcher on Flip devices. Do not change
     * the default handler or send any message, only open the same smsto URI. */
    private fun openSmsFromKeypad(destination: String) {
        if (isFinishing || isDestroyed || callStarted) return
        startActivityOnTop(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", destination, null)))
    }

    private fun verifyMessageContact(action: MessageAction, accepted: () -> Unit) {
        if (!messageActionCurrent(action)) return
        val source = action.selection
        val recipient = source.recipient ?: return
        val ignored = config.ignoredContactSources.toSet()
        fun finish(valid: Boolean) {
            if (!messageActionCurrent(action)) {
                if (messageAction === action) cancelMessageAction()
                return
            }
            if (!valid) {
                cancelMessageAction()
                toast(R.string.port_phone_no_action_number)
            } else accepted()
        }
        if (!recipient.privateProvider && source.privateOwner != null) {
            // Phone-local private storage has its own namespace, not a public raw ID.
            runCatching {
                getVisibleContacts(onlyWithNumbers = true, mergeDuplicates = false) { rows ->
                    finish(SMT_PRIVATE !in ignored && source.privateOwner.uniqueIn(
                        rows.filter { it.isPrivate() }.map { it.privateOwner() }))
                }
            }.onFailure { finish(false) }
            return
        }
        val app = applicationContext
        MessageContactVerifier.verify({
            if (!PhoneContactsIndex.regionMatchesCurrent(app)) false
            else if (recipient.privateProvider) {
                source.companion != null && SMT_PRIVATE !in ignored &&
                    app.readShomerPrivateContacts().let { fresh ->
                        fresh.status == PrivateContactsStatus.READY &&
                            source.privateOwner?.uniqueIn(fresh.contacts.map { it.privateOwner() }) == true
                    }
            } else source.publicOwner?.let { owner ->
                source.publicProof?.let { app.verifyPublicMessageOwner(owner, ignored, it) }
            } == true
        }, ::finish)
    }

    /** The menu works on the focused suggestion when there is one, else on the typed number. */
    private fun showMenu() {
        if (callStarted) return
        val suggestion = (focusedTarget() ?: return).suggestion
        val contact = suggestion?.contact
        val typedNumber = number

        fun targetIsCurrent() = !callStarted && number == typedNumber && !isFinishing && !isDestroyed &&
            (suggestion == null || isCurrent(suggestion, typedNumber))
        val targetName = contact?.getNameToDisplay() ?: typedNumber
        val hasNumber = if (contact == null) typedNumber.isNotBlank() else contact.phoneNumbers.isNotEmpty()

        fun chooseNumber(smsOnly: Boolean = false, action: (String) -> Unit) =
            chooseTargetNumber(contact, typedNumber, smsOnly) { destination ->
                if (targetIsCurrent()) withVerifiedPublicSuggestion(suggestion, typedNumber) { action(destination) }
            }

        dpadPopupMenu(binding.dialpadNumber).apply {
            menu.apply {
                if (contact != null) {
                    add(0, R.id.dpad_open_contact, 0, R.string.port_open_contact)
                }
                if (hasNumber) {
                    if (areMultipleSIMsAvailable()) {
                        add(0, R.id.dpad_call_with_sim, 0, R.string.select_sim)
                    }
                    if (contact == null) {
                        add(0, VIEW_NUMBER_ID, 1, R.string.port_dialpad_review_number)
                        add(0, R.id.add_number_to_contact, 1, R.string.add_number_to_contact)
                    }
                    add(0, R.id.dpad_send_sms, 2, org.fossify.commons.R.string.send_sms)
                    if (contact == null) {
                        add(0, R.id.dpad_add_pause, 3, R.string.dpad_add_pause)
                        add(0, R.id.dpad_add_wait, 4, R.string.dpad_add_wait)
                    }
                }
                add(0, R.id.dpad_speed_dial, 5, R.string.speed_dial)
            }

            setOnMenuItemClickListener { item ->
                if (!targetIsCurrent()) return@setOnMenuItemClickListener false
                when (item.itemId) {
                    R.id.dpad_open_contact -> suggestion?.let(::openSuggestion)
                    R.id.dpad_call_with_sim -> chooseNumber { destination ->
                        startCallWithConfirmationCheck(recipient = destination, name = targetName, forceSimSelector = true,
                            onCallIntentLaunched = submittedCallback())
                    }

                    VIEW_NUMBER_ID -> getAlertDialogBuilder()
                        .setTitle(R.string.port_dialpad_review_number)
                        .setMessage(typedNumber)
                        .setPositiveButton(android.R.string.ok, null).show()
                    R.id.add_number_to_contact -> startAddContactIntent(typedNumber)
                    R.id.dpad_send_sms -> chooseNumber(smsOnly = true) { destination -> openSmsFromKeypad(destination) }
                    R.id.dpad_add_pause -> type(',')
                    R.id.dpad_add_wait -> type(';')
                    R.id.dpad_speed_dial -> startActivity(Intent(this@DialpadActivity, ManageSpeedDialActivity::class.java))
                }
                true
            }
            show()
        }
    }

    // ---- matching contacts ----

    private fun loadContacts() {
        val request = ++contactLoadGeneration
        PhoneContactsIndex.load(this, this) { snapshot ->
            if (request != contactLoadGeneration || isFinishing || isDestroyed ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@load
            val sameLookup = contactsSnapshot === snapshot && snapshot != null &&
                (!publicOnly || snapshot.publicDialpad === snapshot.dialpad)
            clearPublicLease()
            if (sameLookup) return@load
            lastLookup = null
            contactsSnapshot = snapshot
            updateSuggestions(number)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) {
            // Preserve the real focused owner before superclass/window callbacks
            // can transfer focus or onPause removes action authority.
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) rememberMessageDeparture()
            cancelKeysAndTone()
        }
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            resetMessageHandoff()
            if (resumeContactFocus != null && contactsSnapshot != null) updateSuggestions(number)
            recoverOnReturn()
        }
    }

    override fun onPause() {
        // The real Messages key pauses this screen before asking which number was selected.
        rememberMessageDeparture()
        if (messageAction?.choosing == true) cancelMessageAction()
        entryGeneration++
        pendingPublicAction = null
        cancelKeysAndTone()
        redial.invalidate()
        suggestionJob?.cancel()
        suggestionGeneration++
        // No action authority while paused, but do not detach RecyclerView's focused
        // row while the transient system handoff is still visible. The observer
        // remains installed until real stop, so a privacy/source change clears it.
        contactsSnapshot = null
        lastLookup = null
        contactLoadGeneration++
        super.onPause()
        cursorHandler.removeCallbacksAndMessages(null)
    }

    override fun onDestroy() {
        outgoingUiHandler.removeCallbacks(awaitCallScreen)
        resetMessageHandoff()
        cancelMessageAction()
        PhoneContactsIndex.removeListener(contactsChanged)
        PhoneContactsIndex.removePublicListener(publicContactsReady)
        clearPublicLease()
        resumeContactFocus = null
        toneGeneratorHelper?.release()
        toneGeneratorHelper = null
        super.onDestroy()
    }

    private fun cancelKeysAndTone() {
        openingHold.cancel()
        localComposition.reset()
        dialHold.cancel()
        cancelConfirmationKey()
        dialToneKey = null
        toneGeneratorHelper?.stopImmediately()
    }

    /**
     * The number with a blinking cursor after it, so it's clear the keys type into it; while a contact below is picked
     * the cursor is hidden. The hidden cursor stays as an invisible character, so the number doesn't move.
     */
    private fun showNumber() {
        val right = if (number.isEmpty() && CallManager.hasActiveCall()) R.string.port_softkey_back_to_call else R.string.port_softkey_dial
        if (shownDialSoftkey != right) {
            shownDialSoftkey = right
            SoftKeys.setLabels(binding.dialpadSoftkeys.root, R.string.port_softkey_menu, right)
        }
        val cursorColor = if (binding.dialpadNumber.isFocused && !rawFocusNeedsUser && cursorShown)
            getProperPrimaryColor() else Color.TRANSPARENT
        updateNumberUnderline()
        binding.dialpadNumber.text = SpannableStringBuilder(number).append(CURSOR, ForegroundColorSpan(cursorColor), 0)
    }

    private fun updateNumberUnderline() {
        val selected = binding.dialpadNumber.isFocused && !rawFocusNeedsUser
        binding.dialpadDivider.setBackgroundColor(if (selected) getProperPrimaryColor() else getProperTextColor())
        binding.dialpadDivider.alpha = if (selected) 1f else .25f
    }

    /** Typing keeps the cursor on, it starts blinking again after a pause. */
    private fun restartCursorBlink() {
        cursorHandler.removeCallbacksAndMessages(null)
        cursorShown = true
        showNumber()
        cursorHandler.postDelayed(blinkCursor, CURSOR_BLINK_MS)
    }

    private val blinkCursor = object : Runnable {
        override fun run() {
            cursorShown = !cursorShown
            showNumber()
            cursorHandler.postDelayed(this, CURSOR_BLINK_MS)
        }
    }

    private fun numberChanged() {
        pendingPublicAction = null
        restartCursorBlink()
        // typing goes on in the number even when a contact below was picked
        if (!binding.dialpadNumber.isFocused) {
            binding.dialpadNumber.requestFocus()
        }

        val text = number
        updateSuggestions(text)
    }

    private fun updateSuggestions(text: String) {
        if (clearExpiredProvisional()) return
        val generation = ++suggestionGeneration
        suggestionJob?.cancel()
        val snapshot = contactsSnapshot
        if (!PhoneContactsIndex.isCurrent(this, snapshot) || snapshot == null || text.none(Char::isDigit)) {
            lastLookup = null
            applySuggestions(text, emptyList(), null)
            return
        }
        val previous = lastLookup
        val lookup = if (publicOnly) snapshot.publicDialpad else snapshot.dialpad
        suggestionJob = lifecycleScope.launch {
            val old = (binding.dialpadList.adapter as? ContactsAdapter)?.contacts.orEmpty()
            val oldQuery = shownSuggestions
            val (result, diff) = withContext(Dispatchers.Default) {
                android.os.Trace.beginSection("Phone.dialpad.search")
                try {
                    val matches = lookup.search(text, previous) { ensureActive() }
                    val changes = ContactsAdapter.dialpadDiff(old, matches.matches.map { it.contact }, oldQuery != text)
                    matches to changes
                } finally { android.os.Trace.endSection() }
            }
            if (clearExpiredProvisional()) return@launch
            if (generation == suggestionGeneration && number == text && !isFinishing &&
                PhoneContactsIndex.isCurrent(this@DialpadActivity, snapshot) &&
                contactsSnapshot === snapshot && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                lastLookup = result
                PhonePerf.record("dialpad_publish")
                applySuggestions(text, result.matches, result.exact?.contact, diff)
            }
        }
    }

    /** Revocation and real stop must synchronously remove old bound holders,
     * not queue a range removal while the RecyclerView is GONE. Ordinary
     * same-generation query updates and transient chooser focus stay untouched. */
    private fun clearSuggestionsAndDetach() {
        applySuggestions(number, emptyList(), null, clearingProjection = true)
        binding.dialpadList.adapter = null
    }

    private fun applySuggestions(text: String, filtered: List<PhoneContactsIndex.Entry>, exact: Contact?, diff: androidx.recyclerview.widget.DiffUtil.DiffResult? = null, clearingProjection: Boolean = false) {
        cancelConfirmationKey()
        binding.root.cancelDpadFocusRetry()
        val list = binding.dialpadList
        val oldFocusedRow = currentFocus?.let(list::findContainingItemView)
        if (oldFocusedRow != null) {
            holdRowFocus()
            // A same-query, same-source targeted update can replace the Contact
            // object without changing its exact identity. Restore only that row,
            // never a bare adapter position or an identity from a revoked epoch.
            if (resumeContactFocus == null && shownSuggestions == text &&
                shownGeneration == PhoneContactsIndex.currentGeneration()) {
                val oldContact = (list.adapter as? ContactsAdapter)?.contacts?.getOrNull(list.getChildAdapterPosition(oldFocusedRow))
                oldContact?.let { contact -> shownContacts[contact]?.let { privateProvider ->
                    resumeContactFocus = ResumeContactFocus(text, draftRevision,
                        PhoneContactsIndex.currentGeneration(), recipientOf(contact, privateProvider))
                } }
            }
        }
        if (filtered.isEmpty() && rawFocusNeedsUser && !binding.root.isFocused) {
            // Do not let RecyclerView's disappearing row push focus onto the number.
            binding.root.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
            binding.root.requestFocus()
            binding.root.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        shownSuggestions = text
        shownGeneration = contactsSnapshot?.generation?.takeIf { filtered.isNotEmpty() }
        val contacts = filtered.map { it.contact }
        shownContacts = IdentityHashMap<Contact, Boolean>().apply {
            filtered.forEach { put(it.contact, it.privateProvider) }
        }
        binding.dialpadName.text = exact?.getNameToDisplay().orEmpty()
        binding.dialpadName.beVisibleIf(exact != null)
        val adapter = binding.dialpadList.adapter as? ContactsAdapter
        if (adapter == null) {
            ContactsAdapter(
                activity = this,
                contacts = ArrayList(contacts),
                recyclerView = binding.dialpadList,
                highlightText = text,
                allowLongClick = false,
                itemClick = {
                    if (!binding.dialpadList.hasPendingAdapterUpdates()) {
                        suggestionFor(it as Contact)?.let(::callSuggestion)
                    }
                }
            ).apply {
                binding.dialpadList.adapter = this
            }
        } else {
            // Contact hash codes need not include a phone-number edit or the provider.
            adapter.updateDialpadItems(contacts, text, diff)
        }

        binding.dialpadList.beVisibleIf(filtered.isNotEmpty())
        binding.dialpadEmptyArea.beVisibleIf(filtered.isEmpty())
        val saved = resumeContactFocus
        if (saved != null) {
            if (saved.typed != number || saved.draft != draftRevision ||
                saved.generation != PhoneContactsIndex.currentGeneration()) resumeContactFocus = null
            else if (contactsSnapshot != null && PhoneContactsIndex.isCurrent(this, contactsSnapshot) &&
                (!publicOnly || publicLease?.active(SystemClock.elapsedRealtime(), PhoneContactsIndex.currentGeneration()) == true)) {
                val matching = filtered.indices.filter {
                    recipientOf(filtered[it].contact, filtered[it].privateProvider) == saved.recipient
                }
                if (matching.size == 1 && hasWindowFocus()) {
                    val selected = currentFocus?.let(list::findContainingItemView)?.let(list::getChildAdapterPosition)
                    if (selected == matching.single() && !list.hasPendingAdapterUpdates()) {
                        resumeContactFocus = null
                    } else {
                        list.focusItem(matching.single(), waitForLayout = true, onFinished = {
                            if (resumeContactFocus === saved && focusedTarget()?.suggestion?.recipient == saved.recipient)
                                resumeContactFocus = null
                        })
                    }
                } else if (matching.size != 1 && !publicOnly && !clearingProjection) resumeContactFocus = null
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, resultData: Intent?) {
        super.onActivityResult(requestCode, resultCode, resultData)
        if (requestCode == REQUEST_CODE_SET_DEFAULT_DIALER && isOwnDefaultDialer()) {
            // Returning from the role prompt is not new typing.
            restartCursorBlink()
            updateSuggestions(number)
        }
    }

    // ---- calling ----

    private fun submittedCallback(): () -> Unit {
        val revision = draftRevision
        return {
            if (!isFinishing && !isDestroyed) {
                // placeCall only submits to Telecom. It may take a moment for
                // CallService to bring its UI forward. Keep the exact keypad
                // visible behind the transparent transport until actual stop;
                // finishing it now exposes Home between the two windows.
                when (outgoingUiHandoff.accept(revision, draftRevision,
                    lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))) {
                    OutgoingUiHandoff.Acceptance.STALE -> Unit
                    OutgoingUiHandoff.Acceptance.CLOSE_STOPPED -> finish()
                    OutgoingUiHandoff.Acceptance.KEEP_VISIBLE -> {
                        outgoingRecoveryAt = SystemClock.elapsedRealtime() + 8_000L
                        outgoingRecoveryChecks = 0
                        outgoingRecoveryOpened = false
                        outgoingRecoveryHinted = false
                        outgoingUiHandler.removeCallbacks(awaitCallScreen)
                        outgoingUiHandler.postDelayed(awaitCallScreen, 8_000L)
                    }
                }
            }
        }
    }

    private fun initCall(number: String = this.number, name: String? = null) {
        if (callStarted) return
        if (number.isNotEmpty()) {
            redial.invalidate()
            // A dismissed confirmation must not clear the number or mark the dialpad as having started a call.
            startCallWithConfirmationCheck(number, name ?: number, onCallIntentLaunched = submittedCallback())
            return
        }

        // First press fills only. It never places the call.
        if (!hasPermission(PERMISSION_READ_CALL_LOG)) {
            toast(R.string.port_redial_needs_history)
            return
        }

        val request = redial.begin()
        val context = applicationContext
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { RedialHistory.lastOutgoing(context) }
            }
            val active = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && hasWindowFocus() && !isFinishing
            if (!redial.canFill(request, this@DialpadActivity.number, active) || CallManager.hasActiveCall()) return@launch

            result.fold(
                onSuccess = { last ->
                    if (last == null) toast(R.string.port_redial_no_outgoing)
                    else setNumber(last)
                },
                onFailure = { toast(R.string.port_redial_history_unavailable) }
            )
        }
    }

    /** Ringer to vibrate, or from vibrate back to the mode it had before (ring, unless it was silent). */
    private fun toggleVibrate() = toggleRingerVibrate()

    @android.annotation.SuppressLint("MissingPermission")
    private fun callVoicemail() {
        if (callStarted) return
        val submitted = submittedCallback()
        try {
            val telecomManager = getSystemService(android.telecom.TelecomManager::class.java)
            telecomManager.placeCall(Uri.fromParts(android.telecom.PhoneAccount.SCHEME_VOICEMAIL, "", null), Bundle())
            submitted()
        } catch (e: Exception) {
            clearOutgoingUiHandoff()
            toast(R.string.port_voicemail_failed)
        }
    }

    /** Dispatch is never reached by URI prefills, contact updates, or state restoration. */
    private fun runLocallyTypedCode(text: String): Boolean {
        if (!hasWindowFocus() || isFinishing || isDestroyed) return false
        if (text == "*#06#") {
            showImei()
            return true
        }
        if (text.length > 8 && text.startsWith("*#*#") && text.endsWith("#*#*")) {
            val code = text.substring(4, text.length - 4)
            if (code.length in 1..32 && code.all { it in '0'..'9' }) {
                runSecretCode(text, code)
                return true
            }
        }
        return false
    }

    /**
     * *#*#<code>#*#*, run as soon as the last * is typed, no Call press: Android hands it to whichever app answers that
     * code (test menus and the like). Only the phone app may send it on Android 8 and later. The code is then cleared,
     * so a Call press afterwards does not dial it. USSD codes such as *123# do not match and still need Call.
     */
    private fun runSecretCode(typed: String, secretCode: String) {
        if (isOreoPlus() && !isOwnDefaultDialer()) {
            askToBeDefaultDialer()
            return
        }

        try {
            if (isOreoPlus()) {
                getSystemService(TelephonyManager::class.java)?.sendDialerSpecialCode(secretCode)
            } else {
                sendBroadcast(Intent(SECRET_CODE_ACTION, "android_secret_code://$secretCode".toUri()))
            }
            toast(getString(R.string.port_secret_code_sent, typed))
        } catch (e: Exception) {
            toast(R.string.port_secret_code_failed)
        }
        setNumber("")
    }

    /** *#06#: the phone's IMEI numbers, or where to find them when Android keeps them from the app. */
    @android.annotation.SuppressLint("MissingPermission", "HardwareIds")
    private fun showImei() {
        val ids = try {
            val telephonyManager = getSystemService(TelephonyManager::class.java)
            @Suppress("DEPRECATION")
            (0 until telephonyManager.phoneCount).mapNotNull { telephonyManager.getImei(it) }.filter { it.isNotBlank() }
        } catch (e: Exception) {
            emptyList()
        }

        val builder = getAlertDialogBuilder()
            .setTitle(R.string.port_imei)
            .setPositiveButton(org.fossify.commons.R.string.ok, null)
        if (ids.isEmpty()) {
            builder.setMessage(R.string.port_imei_hidden)
            builder.setNeutralButton(R.string.port_open_about_phone) { _, _ ->
                try {
                    startActivity(Intent(android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS))
                } catch (ignored: Exception) {
                }
            }
        } else {
            builder.setMessage(ids.joinToString("\n"))
        }
        builder.show()
        setNumber("")
    }

    /**
     * Hold the last digit of a quick dial code: the held key's own press already typed its digit, so the code is the
     * whole dial pad text (hold 2 alone -> "2"; 2 typed then 2 held -> "22"). 1 is the voicemail; a saved slot (2 to
     * 99) is called; an empty one offers to set it. False when the text is no code, so other holds can apply.
     */
    private fun holdSpeedDial(): Boolean = when (val hold = SpeedDialCode.onHold(number) { slot ->
        speedDialValues.firstOrNull { it.id == slot }?.isValid() == true
    }) {
        SpeedDialCode.Hold.Voicemail -> {
            callVoicemail()
            true
        }
        is SpeedDialCode.Hold.Dial -> {
            val speedDial = speedDialValues.first { it.id == hold.slot }
            // Preserve the displayed shortcut if the user backs out of confirmation or SIM selection.
            initCall(speedDial.number, speedDial.getName(this))
            true
        }
        is SpeedDialCode.Hold.OfferToSet -> {
            offerToSetSpeedDial(hold.slot)
            true
        }
        SpeedDialCode.Hold.None -> false
    }

    /** An empty slot was held: ask whether to set it now (Set opens it in the speed dial list, Cancel keeps the digits). */
    private fun offerToSetSpeedDial(slot: Int) {
        if (isFinishing || isDestroyed) return
        val dialog = getAlertDialogBuilder()
            .setTitle(getString(R.string.speed_dial_empty_title, slot))
            .setMessage(R.string.speed_dial_empty_message)
            .setPositiveButton(R.string.speed_dial_set) { _, _ ->
                startActivity(ManageSpeedDialActivity.getSlotIntent(this, slot))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        homeShortcutDialog = dialog
        dialog.applyOwnedKeypadWindow(this)
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.requestFocusFromTouch()
    }

    private companion object {
        const val VIEW_NUMBER_ID = 1
        const val STATE_ADD_CALL = "dial_add_call"
        const val STATE_INDEPENDENT_ENTRY = "dial_independent_entry"
    }
}
