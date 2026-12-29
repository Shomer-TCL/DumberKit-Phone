package com.shomer.phone.providers

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import com.shomer.phone.BuildConfig
import com.shomer.phone.extensions.config
import com.shomer.phone.helpers.*
import org.fossify.commons.extensions.getSharedPrefs

/**
 * Lets Shomer Settings (com.shomer.settings) read and change the phone app's call options, so both apps
 * show and use the same values. Guarded by com.shomer.phone.permission.CALL_SETTINGS
 * (signature|privileged): only an app signed with our key or a priv-app the ROM allows can use it.
 *
 * content://com.shomer.phone.settings/options  query: rows (key, type, value); update: ContentValues of key=value.
 */
class CallSettingsProvider : ContentProvider() {

    companion object {
        const val AUTHORITY = "${BuildConfig.APPLICATION_ID}.settings"
        val OPTIONS: Uri = Uri.parse("content://$AUTHORITY/options")

        /** The options another app may read and change, with their type and default. */
        val KEYS: Map<String, Pair<Char, Any>> = linkedMapOf(
            FLIP_OPEN_ANSWER to ('b' to true),
            FLIP_CLOSE_END to ('i' to FLIP_CLOSE_END_NOT_SPEAKER),
            OUTER_SCREEN_CALLER to ('b' to true),
            SHOW_RECORD_BUTTON to ('b' to true),
            RECORD_EVERY_CALL to ('b' to false),
            ANSWER_WITH to ('i' to ANSWER_WITH_TALK),
            DIALPAD_BEEPS to ('b' to true),
            DIALPAD_VIBRATION to ('b' to true),
            DISABLE_PROXIMITY_SENSOR to ('b' to false),
            ASSISTED_DIALING to ('b' to false),
            GROUP_SUBSEQUENT_CALLS to ('b' to true),
            OPEN_DIAL_PAD_AT_LAUNCH to ('b' to false),
        )

        /** Checks a value before it is written; null means it is refused. */
        fun clean(key: String, value: Any?): Any? {
            val spec = KEYS[key] ?: return null
            return when (spec.first) {
                'b' -> when (value) {
                    is Boolean -> value
                    is Number -> value.toInt() != 0
                    is String -> when (value) { "true", "1" -> true; "false", "0" -> false; else -> null }
                    else -> null
                }
                'i' -> {
                    val n = when (value) {
                        is Number -> value.toInt()
                        is String -> value.toIntOrNull()
                        else -> null
                    } ?: return null
                    val ok = when (key) {
                        FLIP_CLOSE_END -> n in FLIP_CLOSE_END_OFF..FLIP_CLOSE_END_NOT_SPEAKER
                        ANSWER_WITH -> n == ANSWER_WITH_TALK || n == ANSWER_WITH_ANY_KEY
                        else -> true
                    }
                    if (ok) n else null
                }
                else -> null
            }
        }
    }

    /** The same preferences file the phone app's Config reads and writes (BaseConfig.prefs). */
    private fun prefs() = context!!.getSharedPrefs()

    private fun isSupported(key: String): Boolean =
        key !in setOf(SHOW_RECORD_BUTTON, RECORD_EVERY_CALL) ||
            context?.let(CallRecorder::canRecordCalls) == true

    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val c = MatrixCursor(arrayOf("key", "type", "value"))
        val p = prefs()
        for ((key, spec) in KEYS) {
            if ((selection != null && selection != key) || !isSupported(key)) continue
            val v: Any = when (spec.first) {
                'b' -> if (p.getBoolean(key, spec.second as Boolean)) 1 else 0
                else -> p.getInt(key, spec.second as Int)
            }
            c.addRow(arrayOf(key, spec.first.toString(), v))
        }
        return c
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        values ?: return 0
        val e = prefs().edit()
        var n = 0
        var changed = false
        for (key in values.keySet()) {
            if (!isSupported(key)) continue
            val v = clean(key, values.get(key)) ?: continue
            if (key == FLIP_OPEN_ANSWER) {
                // The external Settings screen must share the very same native write/read-back path.
                changed = true
                // The manifest's signature|privileged guard has already admitted this caller.
                // The native write must run with Phone's own granted permission, not the caller's identity.
                val token = Binder.clearCallingIdentity()
                val result = try { context!!.config.changeFlipOpenAnswer(v as Boolean) }
                    finally { Binder.restoreCallingIdentity(token) }
                if (result != NativeFlipOpenAnswer.Result.FAILED) n++
                continue
            }
            when (v) {
                is Boolean -> e.putBoolean(key, v)
                is Int -> e.putInt(key, v)
            }
            n++
            changed = true
        }
        e.apply()
        if (changed) context!!.contentResolver.notifyChange(OPTIONS, null)
        return n
    }

    override fun getType(uri: Uri) = "vnd.android.cursor.dir/vnd.com.shomer.phone.option"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
}
