package com.shomer.phone.helpers

import android.telecom.Call
import android.telecom.TelecomManager

/** Compare display-relevant details, without retaining a withheld network identity. */
internal data class CallCallerFingerprint(val number: String?, val name: String?, val presentation: Int, val namePresentation: Int) {
    companion object {
        fun capture(call: Call): CallCallerFingerprint {
            val details = call.details
            val numberAllowed = details.handlePresentation == TelecomManager.PRESENTATION_ALLOWED
            val nameAllowed = details.callerDisplayNamePresentation == TelecomManager.PRESENTATION_ALLOWED
            return CallCallerFingerprint(
                details.handle?.toString()?.takeIf { numberAllowed },
                details.callerDisplayName?.takeIf { nameAllowed },
                details.handlePresentation, details.callerDisplayNamePresentation
            )
        }
    }
}
