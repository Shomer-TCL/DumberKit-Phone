package com.shomer.phone.helpers

import android.content.Context
import android.provider.Settings

/** Let Android, not a screen-off heuristic, handle the red End/power key. */
internal object PowerKeyHangup {
    private const val INCALL_POWER_BUTTON_BEHAVIOR = "incall_power_button_behavior"
    private const val HANG_UP = 2

    fun enableNativeWhenAllowed(context: Context) {
        if (!CallPrivileges.canWriteSecureSettings(context)) return
        runCatching {
            val resolver = context.contentResolver
            if (Settings.Secure.getInt(resolver, INCALL_POWER_BUTTON_BEHAVIOR, 1) != HANG_UP) {
                Settings.Secure.putInt(resolver, INCALL_POWER_BUTTON_BEHAVIOR, HANG_UP)
            }
        }
    }
}

internal object LidCallPolicy {
    enum class Action { NONE, ANSWER, END }

    fun action(
        open: Boolean,
        confirmedLidSignal: Boolean,
        ringing: Boolean,
        inCall: Boolean,
        openToAnswer: Boolean,
        closeMode: Int,
        speaker: Boolean
    ): Action = when {
        !confirmedLidSignal || !inCall -> Action.NONE
        open && ringing && openToAnswer -> Action.ANSWER
        !open && !ringing &&
            (closeMode == FLIP_CLOSE_END_ALWAYS || (closeMode == FLIP_CLOSE_END_NOT_SPEAKER && !speaker)) ->
            Action.END
        else -> Action.NONE
    }
}
