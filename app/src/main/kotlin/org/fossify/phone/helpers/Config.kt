package org.fossify.phone.helpers

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.telecom.PhoneAccountHandle
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import org.fossify.commons.helpers.BaseConfig
import org.fossify.phone.extensions.getPhoneAccountHandleModel
import org.fossify.phone.extensions.putPhoneAccountHandle
import org.fossify.phone.models.SpeedDial
import androidx.core.content.edit
import java.util.Locale

class Config(context: Context) : BaseConfig(context) {
    private val hasTouchScreen = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)

    companion object {
        fun newInstance(context: Context) = Config(context)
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

    fun getSpeedDialValues(): ArrayList<SpeedDial> {
        val speedDialType = object : TypeToken<List<SpeedDial>>() {}.type
        val speedDialValues = Gson().fromJson<ArrayList<SpeedDial>>(speedDial, speedDialType) ?: ArrayList(1)

        // quick dial codes 1–99: hold the last digit of the code
        for (i in 1..MAX_SPEED_DIAL_CODE) {
            val speedDial = SpeedDial(i, "", "")
            if (speedDialValues.firstOrNull { it.id == i } == null) {
                speedDialValues.add(speedDial)
            }
        }

        speedDialValues.sortBy { it.id }
        return speedDialValues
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
        get() = prefs.getInt(SHOW_TABS, ALL_TABS_MASK)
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
            return context.resources.getStringArray(org.fossify.phone.R.array.port_default_quick_replies).toList()
        }
        set(quickReplies) = prefs.edit().putString(QUICK_REPLIES, Gson().toJson(quickReplies)).apply()

    /** Abroad, a number dialled without a country code gets the home country's code. */
    var assistedDialing: Boolean
        get() = prefs.getBoolean(ASSISTED_DIALING, false)
        set(assistedDialing) = prefs.edit().putBoolean(ASSISTED_DIALING, assistedDialing).apply()
}
