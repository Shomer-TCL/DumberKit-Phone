package com.shomer.phone.helpers

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.telecom.PhoneAccountHandle
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import org.fossify.commons.helpers.BaseConfig
import org.fossify.commons.helpers.TAB_CALL_HISTORY
import org.fossify.commons.helpers.TAB_CONTACTS
import org.fossify.commons.helpers.TAB_FAVORITES
import com.shomer.phone.extensions.getPhoneAccountHandleModel
import com.shomer.phone.extensions.putPhoneAccountHandle
import com.shomer.phone.models.SpeedDial
import androidx.core.content.edit
import java.util.Locale

class Config(context: Context) : BaseConfig(context) {
    private val hasTouchScreen = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)

    companion object {
        fun newInstance(context: Context) = Config(context)
        private val speedDialLock = Any()
    }

    private val regionHint: String by lazy {
        val telephonyManager = context.getSystemService(TelephonyManager::class.java)
        listOf(
            telephonyManager?.simCountryIso,
            telephonyManager?.networkCountryIso,
            Locale.getDefault().country
        )
            .firstOrNull { !it.isNullOrBlank() }
            ?.uppercase(Locale.US)
            .orEmpty()
    }

    internal fun speedDialState() = SpeedDialCodec.decode(speedDial)
    fun getSpeedDialValues(): ArrayList<SpeedDial> = speedDialState().values

    /** A checked private commit, updating only the selected slot(s). Call off main. */
    internal fun updateSpeedDialSlots(changes: List<SpeedDial>): Boolean = synchronized(speedDialLock) {
        val original = speedDial
        val updated = SpeedDialCodec.update(original, changes) ?: return@synchronized false
        if (prefs.edit().putString(SPEED_DIAL, updated).commit()) return@synchronized true
        prefs.edit().putString(SPEED_DIAL, original).commit()
        false
    }

    fun saveCustomSIM(number: String, handle: PhoneAccountHandle) {
        prefs.edit().putPhoneAccountHandle(
            key = getKeyForCustomSIM(number),
            parcelable = handle
        ).apply()
    }

    fun getCustomSIM(number: String): PhoneAccountHandle? {
        val key = getKeyForCustomSIM(number)
        prefs.getPhoneAccountHandleModel(key, null)?.let {
            return it.toPhoneAccountHandle()
        }

        // fallback for old unstable keys. should be removed in future versions
        val migratedHandle = prefs.all.keys
            .filterIsInstance<String>()
            .filter { it.startsWith(REMEMBER_SIM_PREFIX) }
            .firstOrNull {
                @Suppress("DEPRECATION")
                PhoneNumberUtils.compare(
                    it.removePrefix(REMEMBER_SIM_PREFIX),
                    normalizeCustomSIMNumber(number)
                )
            }?.let { legacyKey ->
                prefs.getPhoneAccountHandleModel(legacyKey, null)?.let {
                    val handle = it.toPhoneAccountHandle()
                    prefs.edit {
                        remove(legacyKey)
                        putPhoneAccountHandle(key, handle)
                    }
                    handle
                }
            }

        return migratedHandle
    }

    fun getNumberNote(number: String): String = prefs.getString(NUMBER_NOTE_PREFIX + normalizeCustomSIMNumber(number), "") ?: ""

    fun setNumberNote(number: String, note: String) {
        val key = NUMBER_NOTE_PREFIX + normalizeCustomSIMNumber(number)
        if (note.isEmpty()) {
            prefs.edit().remove(key).apply()
        } else {
            prefs.edit().putString(key, note).apply()
        }
    }

    /** The SIM picked in Settings for every call, or null for the phone's own choice. */
    var defaultCallSIM: PhoneAccountHandle?
        get() = prefs.getPhoneAccountHandleModel(DEFAULT_CALL_SIM, null)?.toPhoneAccountHandle()
        set(handle) {
            if (handle == null) {
                prefs.edit().remove(DEFAULT_CALL_SIM).apply()
            } else {
                prefs.edit().putPhoneAccountHandle(key = DEFAULT_CALL_SIM, parcelable = handle).apply()
            }
        }

    var askSIMEveryCall: Boolean
        get() = prefs.getBoolean(DEFAULT_CALL_SIM_ASK, false)
        set(ask) = prefs.edit().putBoolean(DEFAULT_CALL_SIM_ASK, ask).apply()

    fun removeCustomSIM(number: String) {
        prefs.edit().remove(getKeyForCustomSIM(number)).apply()
    }

    private fun getKeyForCustomSIM(number: String): String {
        return REMEMBER_SIM_PREFIX + normalizeCustomSIMNumber(number)
    }

    private fun normalizeCustomSIMNumber(number: String): String {
        val decoded = Uri.decode(number).removePrefix("tel:")
        val formatted = PhoneNumberUtils.formatNumberToE164(decoded, regionHint)
        return formatted ?: PhoneNumberUtils.normalizeNumber(decoded)
    }

    var showTabs: Int
        // History remains the launch page. Contacts and Favorites are reached from the menu.
        get() = TAB_CALL_HISTORY or TAB_CONTACTS or TAB_FAVORITES
        set(showTabs) = prefs.edit().putInt(SHOW_TABS, showTabs).apply()

    var groupSubsequentCalls: Boolean
        get() = prefs.getBoolean(GROUP_SUBSEQUENT_CALLS, true)
        set(groupSubsequentCalls) = prefs.edit().putBoolean(GROUP_SUBSEQUENT_CALLS, groupSubsequentCalls).apply()

    var openDialPadAtLaunch: Boolean
        get() = prefs.getBoolean(OPEN_DIAL_PAD_AT_LAUNCH, false)
        set(openDialPad) = prefs.edit().putBoolean(OPEN_DIAL_PAD_AT_LAUNCH, openDialPad).apply()

    var disableProximitySensor: Boolean
        get() = prefs.getBoolean(DISABLE_PROXIMITY_SENSOR, false)
        set(disableProximitySensor) = prefs.edit().putBoolean(DISABLE_PROXIMITY_SENSOR, disableProximitySensor).apply()

    var disableSwipeToAnswer: Boolean
        get() = prefs.getBoolean(DISABLE_SWIPE_TO_ANSWER, false)
        set(disableSwipeToAnswer) = prefs.edit().putBoolean(DISABLE_SWIPE_TO_ANSWER, disableSwipeToAnswer).apply()

    var wasOverlaySnackbarConfirmed: Boolean
        get() = prefs.getBoolean(WAS_OVERLAY_SNACKBAR_CONFIRMED, false)
        set(wasOverlaySnackbarConfirmed) = prefs.edit().putBoolean(WAS_OVERLAY_SNACKBAR_CONFIRMED, wasOverlaySnackbarConfirmed).apply()

    var dialpadVibration: Boolean
        get() = prefs.getBoolean(DIALPAD_VIBRATION, true)
        set(dialpadVibration) = prefs.edit().putBoolean(DIALPAD_VIBRATION, dialpadVibration).apply()

    var hideDialpadNumbers: Boolean
        get() = prefs.getBoolean(HIDE_DIALPAD_NUMBERS, false)
        set(hideDialpadNumbers) = prefs.edit().putBoolean(HIDE_DIALPAD_NUMBERS, hideDialpadNumbers).apply()

    var dialpadBeeps: Boolean
        // DumberKit: silent by default, keypad phones click on their own
        get() = prefs.getBoolean(DIALPAD_BEEPS, false)
        set(dialpadBeeps) = prefs.edit().putBoolean(DIALPAD_BEEPS, dialpadBeeps).apply()

    var alwaysShowFullscreen: Boolean
        // DumberKit: on by default, DumberOS turns heads-up notifications off and that also hides the full screen call
        get() = prefs.getBoolean(ALWAYS_SHOW_FULLSCREEN, true)
        set(alwaysShowFullscreen) = prefs.edit().putBoolean(ALWAYS_SHOW_FULLSCREEN, alwaysShowFullscreen).apply()

    var dpadScreenOffAsked: Boolean
        get() = prefs.getBoolean(DPAD_SCREEN_OFF_ASKED, false)
        set(dpadScreenOffAsked) = prefs.edit().putBoolean(DPAD_SCREEN_OFF_ASKED, dpadScreenOffAsked).apply()

    var dpadTouchEnabled: Boolean
        // on by default only where there is a real touch screen (issue #2): the first-start prompts, the system's
        // own permission screens among them, could hardly be answered with the keys alone; keypad-only phones keep
        // touches off as before. Once set in the settings, that choice stands.
        get() = prefs.getBoolean(DPAD_TOUCH_ENABLED, hasTouchScreen)
        set(dpadTouchEnabled) = prefs.edit().putBoolean(DPAD_TOUCH_ENABLED, dpadTouchEnabled).apply()

    /** The messages offered when declining a call with a text; editable in the settings. */
    var quickReplies: List<String>
        get() {
            val saved = prefs.getString(QUICK_REPLIES, null)
            if (saved != null) {
                try {
                    val list = Gson().fromJson<List<String>>(saved, object : TypeToken<List<String>>() {}.type)
                    if (!list.isNullOrEmpty()) {
                        return list
                    }
                } catch (ignored: Exception) {
                }
            }
            return context.resources.getStringArray(com.shomer.phone.R.array.port_default_quick_replies).toList()
        }
        set(quickReplies) = prefs.edit().putString(QUICK_REPLIES, Gson().toJson(quickReplies)).apply()

    /** Abroad, a number dialled without a country code gets the home country's code. */
    var assistedDialing: Boolean
        get() = prefs.getBoolean(ASSISTED_DIALING, false)
        set(assistedDialing) = prefs.edit().putBoolean(ASSISTED_DIALING, assistedDialing).apply()

    /** Which keys answer a ringing call: the green Talk key only, or any key except End, Back, Menu and volume. */
    var answerWith: Int
        get() = prefs.getInt(ANSWER_WITH, ANSWER_WITH_TALK)
        set(answerWith) = prefs.edit().putInt(ANSWER_WITH, answerWith).apply()

    /** The ringer mode before holding # in the dialer switched to vibrate, to go back to. */
    var ringerBeforeVibrate: Int
        get() = prefs.getInt("port_ringer_before_vibrate", android.media.AudioManager.RINGER_MODE_NORMAL)
        set(mode) = prefs.edit().putInt("port_ringer_before_vibrate", mode).apply()

    /** On a flip phone, opening the flip answers a ringing call. */
    var flipOpenAnswer: Boolean
        get() = prefs.getBoolean(FLIP_OPEN_ANSWER, true)
        set(enabled) { changeFlipOpenAnswer(enabled) }

    /** Persist before mirroring TCL Telecom. A local preference alone cannot stop the OEM answering. */
    internal fun changeFlipOpenAnswer(enabled: Boolean): NativeFlipOpenAnswer.Result =
        NativeFlipOpenAnswer.changePreference(context, enabled)

    /** On a flip phone, closing the flip ends the call: never, always, or only when the speaker is off. */
    var flipCloseEnd: Int
        get() = prefs.getInt(FLIP_CLOSE_END, FLIP_CLOSE_END_NOT_SPEAKER)
        set(flipCloseEnd) = prefs.edit().putInt(FLIP_CLOSE_END, flipCloseEnd).apply()

    /** The value the flip sensor reported while the flip was open (learned while a key of the main keypad was pressed). */
    var flipSensorOpenValue: Float
        get() = prefs.getFloat(FLIP_SENSOR_OPEN_VALUE, Float.NaN)
        set(flipSensorOpenValue) = prefs.edit().putFloat(FLIP_SENSOR_OPEN_VALUE, flipSensorOpenValue).apply()

    var flipSensorName: String
        get() = prefs.getString(FLIP_SENSOR_NAME, "") ?: ""
        set(flipSensorName) = prefs.edit().putString(FLIP_SENSOR_NAME, flipSensorName).apply()

    /** Shows who is calling on the outside screen of a flip phone, when Android can see that screen. */
    var outerScreenCaller: Boolean
        get() = prefs.getBoolean(OUTER_SCREEN_CALLER, true)
        set(outerScreenCaller) = prefs.edit().putBoolean(OUTER_SCREEN_CALLER, outerScreenCaller).apply()

    var showRecordButton: Boolean
        get() = prefs.getBoolean(SHOW_RECORD_BUTTON, true)
        set(showRecordButton) = prefs.edit().putBoolean(SHOW_RECORD_BUTTON, showRecordButton).apply()

    var recordEveryCall: Boolean
        get() = prefs.getBoolean(RECORD_EVERY_CALL, false)
        set(recordEveryCall) = prefs.edit().putBoolean(RECORD_EVERY_CALL, recordEveryCall).apply()

    /** The audio source that last recorded both sides on this phone, tried first next time (-1: not known yet). */
    var recordingSource: Int
        get() = prefs.getInt(RECORDING_SOURCE, -1)
        set(recordingSource) = prefs.edit().putInt(RECORDING_SOURCE, recordingSource).apply()
}
