package com.shomer.phone.activities

import android.content.Intent
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.applyColorFilter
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
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.extensions.checkAppSideloading
import org.fossify.commons.extensions.getPhoneNumberTypeText
import org.fossify.commons.extensions.getMyContactsCursor
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.launchSendSMSIntent
import org.fossify.commons.extensions.updateTextColors
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.ContactsHelper
import org.fossify.commons.helpers.MyContactsContentProvider
import org.fossify.commons.helpers.SMT_PRIVATE
import org.fossify.commons.helpers.PERMISSION_READ_CALL_LOG
import org.fossify.commons.helpers.REQUEST_CODE_SET_DEFAULT_DIALER
import org.fossify.commons.helpers.isOreoPlus
import org.fossify.commons.models.RadioItem
import org.fossify.commons.models.contacts.Contact
import com.shomer.phone.R
import com.shomer.phone.extensions.isOwnDefaultDialer
import com.shomer.phone.adapters.ContactsAdapter
import com.shomer.phone.databinding.ActivityDialpadBinding
import com.shomer.phone.dialogs.DpadRadioGroupDialog
import com.shomer.phone.extensions.areMultipleSIMsAvailable
import com.shomer.phone.extensions.config
import com.shomer.phone.extensions.startAddContactIntent
import com.shomer.phone.extensions.startCallWithConfirmationCheck
import com.shomer.phone.helpers.showStatusBar
import com.shomer.phone.helpers.MAX_SPEED_DIAL_CODE
import com.shomer.phone.helpers.MIN_SPEED_DIAL_CODE
import com.shomer.phone.helpers.DIALPAD_TONE_LENGTH_MS
import com.shomer.phone.helpers.CallManager
import com.shomer.phone.helpers.DialpadOpeningHandoff
import com.shomer.phone.helpers.DialpadNumberMatch
import com.shomer.phone.helpers.OutgoingDialPolicy
import com.shomer.phone.extensions.parseTelPrefill
import com.shomer.phone.helpers.DialpadNameKeys
import com.shomer.phone.helpers.DialpadOpeningHold
import com.shomer.phone.helpers.DialpadPress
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

class DialpadActivity : SimpleActivity() {
    private val binding by viewBinding(ActivityDialpadBinding::inflate)

    private var number = ""
    private val localComposition = OutgoingDialPolicy.LocalComposition()
    private val redial = RedialRequest()
    private val openingHold = DialpadOpeningHold()
    private val dialHold = DialpadPress()
    private val confirmPress = DialpadPress()
    private var dialToneKey: OpeningDigitKey? = null

    private enum class ConfirmAction { Activate, Call, Menu }
    private data class ContactKey(val rawId: Int, val contactId: Int)
    private data class ConfirmTarget(
        val action: ConfirmAction, val number: String, val contact: ContactKey?,
        val activityFocus: android.view.View?
    )
    private var confirmTarget: ConfirmTarget? = null
    private data class IndexedContact(val contact: Contact, val nameKeys: List<String>)
    private var allContacts: List<IndexedContact> = emptyList()
    private var contactLoad: Job? = null
    private var suggestionJob: Job? = null
    private var suggestionGeneration = 0L
    private var shownSuggestions = ""
    private var contactLoadGeneration = 0L
    private var speedDialValues = ArrayList<SpeedDial>()
    private var toneGeneratorHelper: ToneGeneratorHelper? = null
    private var backLongPressed = false
    private var callStarted = false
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

        // the typed number holds the focus, ↓ moves into the matching contacts
        binding.dialpadNumber.requestFocusFromTouch()
        // the cursor shows only while the keys type into the number
        binding.dialpadNumber.setOnFocusChangeListener { _, _ -> showNumber() }
        val restored = savedInstanceState?.getString(STATE_NUMBER)
        if (restored == null) checkDialIntent() else number = restored
        if (savedInstanceState == null) {
            openingHold.arm(DialpadOpeningHandoff.shared.claim(
                intent.getStringExtra(DialpadOpeningHandoff.EXTRA_TOKEN), number, SystemClock.uptimeMillis()
            ))
        }
        showNumber()
        binding.root.viewTreeObserver.addOnGlobalFocusChangeListener { previous, current ->
            if (previous !== current) cancelConfirmationKey()
        }

    }

    override fun onSaveInstanceState(outState: Bundle) {
        // UI text only. Do not save an armed gesture, delayed redial or call submission.
        outState.putString(STATE_NUMBER, number.take(MAX_VISIBLE_DIAL_STATE))
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        val textColor = getProperTextColor()
        binding.dialpadHolder.setBackgroundColor(getProperBackgroundColor())
        updateTextColors(binding.dialpadHolder)
        binding.dialpadDivider.setBackgroundColor(textColor)
        listOf(binding.dialpadNumber, binding.dialpadName).forEach { it.setTextColor(textColor) }
        binding.dialpadNumberIcon.applyColorFilter(getProperPrimaryColor())
        restartCursorBlink()
        showStatusBar(getProperBackgroundColor())
        // speed dials changed in the settings while the dialer stayed open count right away
        speedDialValues = config.getSpeedDialValues()
        loadContacts()
        updateSuggestions(number)
    }

    override fun onStop() {
        super.onStop()
        // leaving the dialer in any way (a call, End to the launcher, closing the flip, the screen going off) throws
        // the typed digits away, so the next number never starts with the old one
        if (!isChangingConfigurations) {
            setNumber("")
        }
        // the call screen took over: after the call the app returns to the call history, not to an empty dialer
        if (callStarted && !isChangingConfigurations) {
            finish()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        cancelKeysAndTone()
        redial.invalidate()
        setIntent(intent)
        if (checkDialIntent()) {
            numberChanged()
        }
    }

    private fun checkDialIntent(): Boolean {
        localComposition.reset()
        val action = intent.action
        if (action != Intent.ACTION_DIAL && action != Intent.ACTION_VIEW) return false
        // Treat every public request as a passive edit, including on a reused Activity.
        val data = intent.data
        val parsed = parseTelPrefill(data)
        number = parsed?.dial.orEmpty()
        if (data != null && parsed == null) toast(R.string.port_invalid_dial_number)
        return true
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
            val contact = focusedContact()?.let { ContactKey(it.rawId, it.contactId) }
            val target = ConfirmTarget(action, number, contact, currentFocus)
            if (fresh && active && !event.isCanceled) {
                confirmTarget = target
                confirmPress.begin(key, event.eventTime, number, physicalOnly = false)
            } else if (event.action == KeyEvent.ACTION_UP && confirmPress.owns(key)) {
                val commit = confirmTarget == target && confirmPress.release(
                    key, event.eventTime, now, number, active, event.isCanceled, minimumAge = 0L
                )
                cancelConfirmationKey()
                if (commit) when (action) {
                    ConfirmAction.Activate -> focusedContact()?.let { startContactDetailsIntent(it) } ?: initCall()
                    ConfirmAction.Call -> callOrReturn()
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

    private fun callOrReturn() {
        if (number.isEmpty() && focusedContact() == null && CallManager.hasActiveCall()) {
            startActivity(CallActivity.getStartIntent(this))
        } else {
            callFocusedOrTyped()
        }
    }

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
                if (binding.dialpadNumber.isFocused) {
                    if (shownSuggestions == number) binding.dialpadList.focusItem(0)
                    return true
                }
            }

            KeyEvent.KEYCODE_DPAD_UP -> {
                val list = binding.dialpadList
                val focused = currentFocus
                val row = focused?.let { list.findContainingItemView(it) }
                if (row != null && list.getChildAdapterPosition(row) == 0) {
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
                // hold 0: + for international numbers, unless the number is a speed dial
                stopTone()
                if (!speedDial() && number.endsWith("0")) setNumber(number.dropLast(1) + "+")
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
                // hold 1 alone: voicemail; hold the last digit of a configured speed dial
                if (number == "1") callVoicemail() else speedDial()
            }

            else -> return false
        }
        return true
    }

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
                    if (number.isEmpty()) {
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
        openingHold.cancel()
        redial.invalidate()
        val keypadOnly = localComposition.replace(number, localKeyDown)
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

    /** The suggested contact the focus is on, or null when the focus is on the number. */
    private fun focusedContact(): Contact? {
        if (shownSuggestions != number) return null
        val list = binding.dialpadList
        val row = currentFocus?.let { list.findContainingItemView(it) } ?: return null
        val position = list.getChildAdapterPosition(row)
        return (list.adapter as? ContactsAdapter)?.contacts?.getOrNull(position)
    }

    /** The menu works on the focused suggestion when there is one, else on the typed number. */
    private fun showMenu() {
        val contact = focusedContact()
        val typedNumber = number
        val targetName = contact?.getNameToDisplay() ?: typedNumber
        val choices = contact?.phoneNumbers.orEmpty().mapNotNull { phone ->
            val destination = phone.normalizedNumber.ifBlank { phone.value }.trim()
            if (destination.isEmpty()) return@mapNotNull null
            val shownNumber = phone.value.ifBlank { destination }
            val type = getPhoneNumberTypeText(phone.type, phone.label)
            val label = if (type.isBlank()) shownNumber else getString(R.string.port_dialpad_number_with_label, shownNumber, type)
            destination to label
        }
        val hasNumber = if (contact == null) typedNumber.isNotBlank() else choices.isNotEmpty()

        fun chooseNumber(action: (String) -> Unit) {
            when {
                contact == null -> if (typedNumber.isNotBlank()) action(typedNumber)
                choices.size == 1 -> action(choices.single().first)
                choices.size > 1 -> DpadRadioGroupDialog(
                    this@DialpadActivity,
                    ArrayList(choices.mapIndexed { id, (destination, label) -> RadioItem(id, label, destination) }),
                    DialpadNumberMatch.preferredIndex(typedNumber, choices.map { it.first }),
                    R.string.port_dialpad_choose_number
                ) { selection ->
                    if (!isFinishing && !isDestroyed) action(selection as String)
                }
            }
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
                when (item.itemId) {
                    R.id.dpad_open_contact -> contact?.let { startContactDetailsIntent(it) }
                    R.id.dpad_call_with_sim -> chooseNumber { destination ->
                        startCallWithConfirmationCheck(recipient = destination, name = targetName, forceSimSelector = true) {
                            callStarted = true
                        }
                    }

                    VIEW_NUMBER_ID -> getAlertDialogBuilder()
                        .setTitle(R.string.port_dialpad_review_number)
                        .setMessage(typedNumber)
                        .setPositiveButton(android.R.string.ok, null).show()
                    R.id.add_number_to_contact -> startAddContactIntent(typedNumber)
                    R.id.dpad_send_sms -> chooseNumber { destination -> launchSendSMSIntent(destination) }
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
        ContactsHelper(this).getContacts(showOnlyContactsWithNumbers = true) { contacts ->
            if (isFinishing || isDestroyed) return@getContacts
            runOnUiThread {
                if (request != contactLoadGeneration || isFinishing || isDestroyed) return@runOnUiThread
                contactLoad?.cancel()
                contactLoad = lifecycleScope.launch {
                    val contactsIndex = withContext(Dispatchers.Default) {
                        val privateContacts = if (SMT_PRIVATE !in config.ignoredContactSources) {
                            runCatching {
                                val cursor = getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true)
                                MyContactsContentProvider.getContacts(this@DialpadActivity, cursor)
                            }.getOrDefault(arrayListOf())
                        } else emptyList()
                        (contacts + privateContacts).sorted().map { contact ->
                            ensureActive()
                            IndexedContact(contact, listOf(contact.getNameToDisplay(), contact.name, contact.nickname)
                                .map(DialpadNameKeys::digits).filter(String::isNotEmpty).distinct())
                        }
                    }
                    if (request == contactLoadGeneration) {
                        allContacts = contactsIndex
                        updateSuggestions(number)
                    }
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) cancelKeysAndTone()
    }

    override fun onPause() {
        cancelKeysAndTone()
        redial.invalidate()
        suggestionJob?.cancel()
        suggestionGeneration++
        contactLoad?.cancel()
        contactLoadGeneration++
        super.onPause()
        cursorHandler.removeCallbacksAndMessages(null)
    }

    override fun onDestroy() {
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
        val contactPicked = currentFocus?.let { binding.dialpadList.findContainingItemView(it) } != null
        val cursorColor = if (!contactPicked && cursorShown) getProperPrimaryColor() else Color.TRANSPARENT
        binding.dialpadNumber.text = SpannableStringBuilder(number).append(CURSOR, ForegroundColorSpan(cursorColor), 0)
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
        restartCursorBlink()
        // typing goes on in the number even when a contact below was picked
        if (!binding.dialpadNumber.isFocused) {
            binding.dialpadNumber.requestFocus()
        }

        val text = number
        updateSuggestions(text)
    }

    private fun updateSuggestions(text: String) {
        val generation = ++suggestionGeneration
        suggestionJob?.cancel()
        val rows = allContacts
        val digits = text.filter { it.isDigit() }
        if (digits.isEmpty()) {
            applySuggestions(text, emptyList(), null)
            return
        }
        suggestionJob = lifecycleScope.launch {
            val (matches, exact) = withContext(Dispatchers.Default) {
                val found = ArrayList<Pair<Contact, Boolean>>()
                for (entry in rows) {
                    ensureActive()
                    val numberMatches = entry.contact.doesContainPhoneNumber(text)
                    if (numberMatches || entry.nameKeys.any { text in it }) found.add(entry.contact to numberMatches)
                }
                val exactDigits = text.filter { it.isDigit() || it == '+' }
                val same = if (exactDigits.length < 3) null else rows.firstOrNull { entry ->
                    entry.contact.phoneNumbers.any {
                        it.normalizedNumber.endsWith(exactDigits) && it.normalizedNumber.length - digits.length <= 4
                    }
                }?.contact
                found.sortedBy { !it.second }.map { it.first } to same
            }
            if (generation == suggestionGeneration && number == text && !isFinishing &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                applySuggestions(text, matches, exact)
            }
        }
    }

    private fun applySuggestions(text: String, filtered: List<Contact>, exact: Contact?) {
        shownSuggestions = text
        binding.dialpadName.text = exact?.getNameToDisplay().orEmpty()
        binding.dialpadName.beVisibleIf(exact != null)
        val adapter = binding.dialpadList.adapter as? ContactsAdapter
        if (adapter == null) {
            ContactsAdapter(
                activity = this,
                contacts = ArrayList(filtered),
                recyclerView = binding.dialpadList,
                highlightText = text,
                allowLongClick = false,
                itemClick = {
                    startCallWithConfirmationCheck(it as Contact) { callStarted = true }
                }
            ).apply {
                binding.dialpadList.adapter = this
            }
        } else {
            adapter.updateItems(filtered, text)
        }

        binding.dialpadList.beVisibleIf(filtered.isNotEmpty())
        binding.dialpadEmptyArea.beVisibleIf(filtered.isEmpty())
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, resultData: Intent?) {
        super.onActivityResult(requestCode, resultCode, resultData)
        if (requestCode == REQUEST_CODE_SET_DEFAULT_DIALER && isOwnDefaultDialer()) {
            numberChanged()
        }
    }

    // ---- calling ----

    private fun callFocusedOrTyped() {
        val list = binding.dialpadList
        val row = currentFocus?.let { list.findContainingItemView(it) }
        if (row != null && shownSuggestions == number) {
            row.performClick()
        } else if (row == null) {
            initCall()
        }
    }

    private fun initCall(number: String = this.number, name: String? = null) {
        if (number.isNotEmpty()) {
            redial.invalidate()
            // A dismissed confirmation must not clear the number or mark the dialpad as having started a call.
            startCallWithConfirmationCheck(number, name ?: number) { callStarted = true }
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
    private fun toggleVibrate() {
        val audioManager = getSystemService(android.media.AudioManager::class.java) ?: return
        val current = audioManager.ringerMode
        val target = if (current == android.media.AudioManager.RINGER_MODE_VIBRATE) {
            config.ringerBeforeVibrate.takeIf { it != android.media.AudioManager.RINGER_MODE_VIBRATE }
                ?: android.media.AudioManager.RINGER_MODE_NORMAL
        } else {
            android.media.AudioManager.RINGER_MODE_VIBRATE
        }
        try {
            audioManager.ringerMode = target
        } catch (e: SecurityException) {
            // leaving or entering silent counts as Do Not Disturb: Android asks for that access first
            toast(R.string.port_vibrate_needs_dnd, android.widget.Toast.LENGTH_LONG)
            try {
                startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            } catch (e: Exception) {
            }
            return
        }
        if (target == android.media.AudioManager.RINGER_MODE_VIBRATE) {
            config.ringerBeforeVibrate = current
        }
        toast(
            when (audioManager.ringerMode) {
                android.media.AudioManager.RINGER_MODE_VIBRATE -> R.string.port_ringer_vibrate
                android.media.AudioManager.RINGER_MODE_SILENT -> R.string.port_ringer_silent
                else -> R.string.port_ringer_normal
            }
        )
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun callVoicemail() {
        setNumber("")
        try {
            callStarted = true
            val telecomManager = getSystemService(android.telecom.TelecomManager::class.java)
            telecomManager.placeCall(Uri.fromParts(android.telecom.PhoneAccount.SCHEME_VOICEMAIL, "", null), Bundle())
        } catch (e: Exception) {
            callStarted = false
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

    /** Hold the last digit of a quick dial code (2 to 99, typed alone): call the number saved on it. */
    private fun speedDial(): Boolean {
        val code = number.toIntOrNull()
        if (number.length <= 2 && !number.startsWith("0") && code != null && code in MIN_SPEED_DIAL_CODE..MAX_SPEED_DIAL_CODE) {
            val speedDial = speedDialValues.firstOrNull { it.id == code }
            if (speedDial?.isValid() == true) {
                // Preserve the displayed shortcut if the user backs out of confirmation or SIM selection.
                initCall(speedDial.number, speedDial.getName(this))
                return true
            }
        }
        return false
    }

    private companion object {
        const val VIEW_NUMBER_ID = 1
        const val STATE_NUMBER = "typed_dial_number"
        const val MAX_VISIBLE_DIAL_STATE = 512
    }
}
