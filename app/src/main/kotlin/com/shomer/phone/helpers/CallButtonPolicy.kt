package com.shomer.phone.helpers

/**
 * Who may use the green Call key shortcut (CallButtonActivity: the call screen during a call, else the call history).
 *
 * Only the home screen. Android sends CALL_BUTTON for a green key that the app in front did not use
 * (PhoneFallbackEventHandler.onKeyUp -> startCallActivity, started from that app's own process, so the app is the
 * referrer), and the Shomer launcher sends it on purpose from its Home screen. From any other app, or from an
 * unknown sender, the key does nothing.
 */
object CallButtonPolicy {
    const val SHOMER_LAUNCHER = "com.shomer.launcher"

    /** [from]: the package that started CALL_BUTTON (Android's own record, not an extra the sender can set).
     *  [home]: the phone's current home app, when known. */
    fun opens(from: String?, home: String?): Boolean {
        if (from.isNullOrBlank()) return false
        return from == SHOMER_LAUNCHER || (!home.isNullOrBlank() && from == home && home != "android")
    }
}
