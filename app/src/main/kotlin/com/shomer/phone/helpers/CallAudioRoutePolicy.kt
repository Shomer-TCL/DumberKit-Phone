package com.shomer.phone.helpers

import android.telecom.CallAudioState

internal object CallAudioRoutePolicy {
    fun opensPicker(supported: Collection<Int>, current: Int? = null): Boolean =
        CallAudioState.ROUTE_BLUETOOTH in supported ||
            (current != CallAudioState.ROUTE_SPEAKER && CallAudioState.ROUTE_SPEAKER !in supported)

    /** Bind a menu row to the action/routing choices shown when it was opened. */
    data class MenuSnapshot(val current: Int?, val endpoints: Set<Int>)

    fun menuSnapshot(current: Int?, supported: Collection<Int>): MenuSnapshot =
        MenuSnapshot(current, pickerRoutes(supported).toSet())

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
