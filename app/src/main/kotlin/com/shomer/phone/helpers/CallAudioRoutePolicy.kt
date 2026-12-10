package com.shomer.phone.helpers

import android.telecom.CallAudioState

internal object CallAudioRoutePolicy {
    fun opensPicker(supported: Collection<Int>): Boolean =
        CallAudioState.ROUTE_BLUETOOTH in supported

    // Wired-or-earpiece is a routing command, not an additional endpoint to list.
    fun pickerRoutes(supported: Collection<Int>): List<Int> =
        supported.filter { it != CallAudioState.ROUTE_WIRED_OR_EARPIECE }.distinct()

    fun maySelect(
        selected: Int,
        offered: Collection<Int>,
        supportedNow: Collection<Int>,
        originalCall: Any,
        currentCall: Any?
    ): Boolean = originalCall === currentCall && selected in offered && selected in pickerRoutes(supportedNow)
}
