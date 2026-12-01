package org.fossify.phone.activities

import android.content.Intent
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.applyColorFilter
import android.text.style.ForegroundColorSpan
import android.text.SpannableStringBuilder
import android.os.Looper
import android.os.Handler
import android.graphics.Color
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.Telephony.Sms.Intents.SECRET_CODE_ACTION
import android.telephony.TelephonyManager
import android.view.KeyEvent
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.checkAppSideloading
import org.fossify.commons.extensions.getMyContactsCursor
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.launchSendSMSIntent
import org.fossify.commons.extensions.normalizeString
import org.fossify.commons.extensions.updateTextColors
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.ContactsHelper
import org.fossify.commons.helpers.KeypadHelper
import org.fossify.commons.helpers.MyContactsContentProvider
import org.fossify.commons.helpers.REQUEST_CODE_SET_DEFAULT_DIALER
import org.fossify.commons.helpers.isOreoPlus
import org.fossify.commons.models.contacts.Contact
import org.fossify.phone.R
import org.fossify.phone.extensions.isOwnDefaultDialer
import org.fossify.phone.adapters.ContactsAdapter
import org.fossify.phone.databinding.ActivityDialpadBinding
import org.fossify.phone.extensions.areMultipleSIMsAvailable
import org.fossify.phone.extensions.config
import org.fossify.phone.extensions.startAddContactIntent
import org.fossify.phone.extensions.startCallWithConfirmationCheck
import org.fossify.phone.helpers.showStatusBar
import org.fossify.phone.helpers.MAX_SPEED_DIAL_CODE
import org.fossify.phone.helpers.MIN_SPEED_DIAL_CODE
import org.fossify.phone.helpers.DIALPAD_TONE_LENGTH_MS
import org.fossify.phone.helpers.CallManager
import org.fossify.phone.extensions.startContactDetailsIntent
import org.fossify.phone.helpers.RecentsHelper
import org.fossify.phone.helpers.ToneGeneratorHelper
import org.fossify.phone.helpers.dpadPopupMenu
import org.fossify.phone.helpers.focusItem
import org.fossify.phone.models.SpeedDial
import java.util.Locale

/**
 * Dialing with the phone's keypad: the digits type the number (no on-screen dialpad, no keyboard), the contacts
 * whose number or T9 name matches it are listed below. Call (or OK) calls, Back deletes, hold 0 types +.
 */
private const val CURSOR = "|"
private const val CURSOR_BLINK_MS = 530L

class DialpadActivity : SimpleActivity() {
    private val binding by viewBinding(ActivityDialpadBinding::inflate)

    private var number = ""
    private var allContacts = ArrayList<Contact>()
    private var speedDialValues = ArrayList<SpeedDial>()
    private var privateCursor: Cursor? = null
    private var toneGeneratorHelper: ToneGeneratorHelper? = null
    private var backLongPressed = false
    private var digitLongPressed = false
    private var callStarted = false
    private val cursorHandler = Handler(Looper.getMainLooper())
    private var cursorShown = true

    private var hasRussianLocale = false
    private val russianCharsMap by lazy {
        hashMapOf(
            'а' to 2, 'б' to 2, 'в' to 2, 'г' to 2,
            'д' to 3, 'е' to 3, 'ё' to 3, 'ж' to 3, 'з' to 3,
            'и' to 4, 'й' to 4, 'к' to 4, 'л' to 4,
            'м' to 5, 'н' to 5, 'о' to 5, 'п' to 5,
            'р' to 6, 'с' to 6, 'т' to 6, 'у' to 6,
            'ф' to 7, 'х' to 7, 'ц' to 7, 'ч' to 7,
            'ш' to 8, 'щ' to 8, 'ъ' to 8, 'ы' to 8,
            'ь' to 9, 'э' to 9, 'ю' to 9, 'я' to 9
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        hasRussianLocale = Locale.getDefault().language == "ru"
        setupEdgeToEdge(padTopSystem = listOf(binding.dialpadHolder), padBottomImeAndSystem = listOf(binding.dialpadList))

        if (checkAppSideloading()) {
            return
        }

        speedDialValues = config.getSpeedDialValues()
        privateCursor = getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true)
        toneGeneratorHelper = ToneGeneratorHelper(this, DIALPAD_TONE_LENGTH_MS)

        // the typed number holds the focus, ↓ moves into the matching contacts
        binding.dialpadNumber.requestFocusFromTouch()
        // the cursor shows only while the keys type into the number
        binding.dialpadNumber.setOnFocusChangeListener { _, _ -> showNumber() }
        checkDialIntent()
        showNumber()

        ContactsHelper(this).getContacts(showOnlyContactsWithNumbers = true) { contacts ->
            gotContacts(contacts)
        }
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
        setIntent(intent)
        if (checkDialIntent()) {
            numberChanged()
        }
    }

    private fun checkDialIntent(): Boolean {
        return if (
            (intent.action == Intent.ACTION_DIAL || intent.action == Intent.ACTION_VIEW)
            && intent.data != null && intent.dataString?.contains("tel:") == true
        ) {
            number = Uri.decode(intent.dataString).substringAfter("tel:")
            true
        } else {
            false
        }
    }

    // ---- keys ----

    /**
     * OK on a suggested contact opens that contact (the green key calls it). Caught here, before the row,
     * because the row would otherwise take OK as its click, which calls.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val ok = event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER
        if (ok && !binding.dialpadNumber.isFocused) {
            val contact = focusedContact()
            if (contact != null) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                    startContactDetailsIntent(contact)
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val char = dialChar(keyCode)
        if (char != null) {
            if (event.repeatCount == 0) {
                digitLongPressed = false
                event.startTracking()
                type(char)
                startTone(char)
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

            KeyEvent.KEYCODE_CALL -> {
                if (event.repeatCount == 0) {
                    // during a call, with nothing typed and nothing picked, the green key goes back to the call
                    val rowFocused = currentFocus?.let { binding.dialpadList.findContainingItemView(it) } != null
                    if (number.isEmpty() && !rowFocused && CallManager.hasActiveCall()) {
                        startActivity(CallActivity.getStartIntent(this))
                    } else {
                        callFocusedOrTyped()
                    }
                }
                return true
            }

            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                // OK on the number calls it (OK on a suggested contact: see dispatchKeyEvent)
                if (binding.dialpadNumber.isFocused) {
                    if (event.repeatCount == 0) {
                        callFocusedOrTyped()
                    }
                    return true
                }

            }

            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (binding.dialpadNumber.isFocused) {
                    binding.dialpadList.focusItem(0)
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
        when (keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DEL -> {
                backLongPressed = true
                setNumber("")
                return true
            }

            KeyEvent.KEYCODE_0 -> {
                // hold 0: + for international numbers, instead of the 0 typed on the press
                digitLongPressed = true
                stopTone()
                if (speedDial()) {
                    return true
                }
                if (number.endsWith("0")) {
                    setNumber(number.dropLast(1) + "+")
                }
                return true
            }

            KeyEvent.KEYCODE_STAR -> {
                digitLongPressed = true
                stopTone()
                if (number.endsWith("*")) {
                    setNumber(number.dropLast(1) + ",")
                }
                return true
            }

            KeyEvent.KEYCODE_POUND -> {
                digitLongPressed = true
                stopTone()
                // hold # with nothing else typed: vibrate on, or back to how the ringer was
                if (number == "#") {
                    setNumber("")
                    toggleVibrate()
                } else if (number.endsWith("#")) {
                    setNumber(number.dropLast(1) + ";")
                }
                return true
            }

            in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> {
                digitLongPressed = true
                stopTone()
                // hold 1 alone: always the voicemail; hold the last digit of 2 to 99: the speed dial on it
                if (number == "1") {
                    callVoicemail()
                } else {
                    speedDial()
                }
                return true
            }
        }
        return super.onKeyLongPress(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (dialChar(keyCode) != null) {
            stopTone()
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

    private fun type(char: Char) {
        setNumber(number + char)
    }

    private fun setNumber(newNumber: String) {
        number = newNumber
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
        val list = binding.dialpadList
        val row = currentFocus?.let { list.findContainingItemView(it) } ?: return null
        val position = list.getChildAdapterPosition(row)
        return (list.adapter as? ContactsAdapter)?.contacts?.getOrNull(position)
    }

    /** The menu works on the focused suggestion when there is one, else on the typed number. */
    private fun showMenu() {
        val contact = focusedContact()
        val target = contact?.phoneNumbers?.firstOrNull()?.normalizedNumber ?: number
        val targetName = contact?.getNameToDisplay() ?: target
        dpadPopupMenu(binding.dialpadNumber).apply {
            menu.apply {
                if (contact != null) {
                    add(0, R.id.dpad_open_contact, 0, R.string.port_open_contact)
                }
                if (target.isNotEmpty()) {
                    if (areMultipleSIMsAvailable()) {
                        add(0, R.id.dpad_call_with_sim, 0, R.string.select_sim)
                    }
                    if (contact == null) {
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
                    R.id.dpad_call_with_sim -> {
                        callStarted = true
                        startCallWithConfirmationCheck(recipient = target, name = targetName, forceSimSelector = true)
                    }

                    R.id.add_number_to_contact -> startAddContactIntent(target)
                    R.id.dpad_send_sms -> launchSendSMSIntent(target)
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

    private fun gotContacts(newContacts: ArrayList<Contact>) {
        allContacts = newContacts

        val privateContacts = MyContactsContentProvider.getContacts(this, privateCursor)
        if (privateContacts.isNotEmpty()) {
            allContacts.addAll(privateContacts)
            allContacts.sort()
        }

        runOnUiThread { numberChanged() }
    }

    override fun onPause() {
        super.onPause()
        cursorHandler.removeCallbacksAndMessages(null)
    }

    /**
     * The number with a blinking cursor after it, so it's clear the keys type into it; while a contact below is picked
     * the cursor is hidden. The hidden cursor stays as an invisible character, so the number doesn't move.
     */
    private fun showNumber() {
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
        if (text == "*#06#") {
            showImei()
            return
        }

        if (text.length > 8 && text.startsWith("*#*#") && text.endsWith("#*#*")) {
            runSecretCode(text, text.substring(4, text.length - 4))
            return
        }

        val digits = text.filter { it.isDigit() }
        val filtered = if (digits.isEmpty()) {
            arrayListOf()
        } else {
            allContacts.filter { contact ->
                var convertedName = KeypadHelper.convertKeypadLettersToDigits(hebrewLettersToDigits(contact.name.normalizeString())).filterNot { it.isWhitespace() }
                if (hasRussianLocale) {
                    convertedName = convertedName.lowercase(Locale.getDefault()).map { russianCharsMap.getOrElse(it) { it } }.joinToString("")
                }

                contact.doesContainPhoneNumber(text) || convertedName.contains(text, true)
            }.sortedWith(compareBy { !it.doesContainPhoneNumber(text) }).toMutableList() as ArrayList<Contact>
        }

        // the typed number belongs to a contact: its name under the number
        val exact = allContacts.firstOrNull { contact -> text.length >= 3 && contact.phoneNumbers.any { it.normalizedNumber.endsWith(text.filter { c -> c.isDigit() || c == '+' }) && it.normalizedNumber.length - digits.length <= 4 } }
        binding.dialpadName.text = exact?.getNameToDisplay().orEmpty()
        binding.dialpadName.beVisibleIf(exact != null)

        val adapter = binding.dialpadList.adapter as? ContactsAdapter
        if (adapter == null) {
            ContactsAdapter(
                activity = this,
                contacts = filtered,
                recyclerView = binding.dialpadList,
                highlightText = text,
                allowLongClick = false,
                itemClick = {
                    callStarted = true
                    startCallWithConfirmationCheck(it as Contact)
                    clearNumberWithDelay()
                }
            ).apply {
                binding.dialpadList.adapter = this
            }
        } else {
            adapter.updateItems(filtered, text)
        }

        binding.dialpadList.beVisibleIf(filtered.isNotEmpty())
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
        if (row != null) {
            row.performClick()
        } else {
            initCall()
        }
    }

    private fun initCall(number: String = this.number, name: String? = null) {
        if (number.isNotEmpty()) {
            callStarted = true
            startCallWithConfirmationCheck(number, name ?: number)
            clearNumberWithDelay()
        } else {
            // empty: Call puts the last dialed number in, like on most phones; codes such as *#06# are skipped
            RecentsHelper(this).getRecentCalls(queryLimit = 30) { calls ->
                val mostRecentNumber = calls.firstOrNull { call ->
                    val n = call.phoneNumber
                    n.isNotEmpty() && !n.contains('*') && !n.contains('#')
                }?.phoneNumber
                if (!mostRecentNumber.isNullOrEmpty()) {
                    runOnUiThread { setNumber(mostRecentNumber) }
                }
            }
        }
    }

    private fun clearNumberWithDelay() {
        lifecycleScope.launch {
            delay(1000)
            setNumber("")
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
                setNumber("")
                initCall(speedDial.number, speedDial.getName(this))
                return true
            }
        }
        return false
    }

    /** Hebrew names on the keypad: the letters as printed on Israeli phone keys (2 דהו, 3 אבג ... 9 סעפ). */
    private fun hebrewLettersToDigits(name: String): String {
        if (name.none { it in '\u05D0'..'\u05EA' }) {
            return name
        }
        return name.map { hebrewKeys[it] ?: it }.joinToString("")
    }

    private val hebrewKeys: Map<Char, Char> by lazy {
        val keys = mapOf(
            '2' to "דהו", '3' to "אבג", '4' to "מםנן", '5' to "יכךל",
            '6' to "זחט", '7' to "רשת", '8' to "צץק", '9' to "סעפף"
        )
        keys.flatMap { (digit, letters) -> letters.map { it to digit } }.toMap()
    }
}
