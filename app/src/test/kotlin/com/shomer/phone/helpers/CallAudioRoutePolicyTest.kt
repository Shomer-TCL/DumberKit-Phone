package com.shomer.phone.helpers

import android.telecom.CallAudioState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallAudioRoutePolicyTest {
    @Test fun noSpeakerUsesPickerEvenWithoutBluetooth() {
        assertTrue(CallAudioRoutePolicy.opensPicker(listOf(earpiece, wired), earpiece))
        assertFalse(CallAudioRoutePolicy.opensPicker(listOf(earpiece, speaker), earpiece))
    }

    @Test fun displayedAudioMenuActionCannotBeReinterpretedAfterRouteChange() {
        val atOpen = CallAudioRoutePolicy.menuSnapshot(bluetooth, listOf(earpiece, speaker, bluetooth))
        assertEquals(atOpen, CallAudioRoutePolicy.menuSnapshot(bluetooth, listOf(bluetooth, speaker, earpiece, bluetooth)))
        assertNotEquals(atOpen, CallAudioRoutePolicy.menuSnapshot(earpiece, listOf(earpiece, speaker, bluetooth)))
        assertNotEquals(atOpen, CallAudioRoutePolicy.menuSnapshot(bluetooth, listOf(earpiece, speaker)))
    }

    private val speaker = CallAudioState.ROUTE_SPEAKER
    private val earpiece = CallAudioState.ROUTE_EARPIECE
    private val bluetooth = CallAudioState.ROUTE_BLUETOOTH
    private val wired = CallAudioState.ROUTE_WIRED_HEADSET
    private val offered = listOf(speaker, earpiece, bluetooth)
    private val call = Any()

    @Test fun pickerAndAudioLabelShareBluetoothDecision() {
        assertTrue(CallAudioRoutePolicy.opensPicker(offered))
        assertFalse(CallAudioRoutePolicy.opensPicker(listOf(speaker, earpiece)))
    }

    @Test fun unpluggedRouteIsNotSelectableButOtherOfferedRoutesStillAre() {
        val now = listOf(speaker, earpiece)
        assertFalse(CallAudioRoutePolicy.maySelect(bluetooth, offered, now, call, call))
        assertTrue(CallAudioRoutePolicy.maySelect(speaker, offered, now, call, call))
    }

    @Test fun staleCallAndUnlistedRouteCannotBeSelected() {
        assertFalse(CallAudioRoutePolicy.maySelect(bluetooth, offered, offered, call, Any()))
        assertFalse(CallAudioRoutePolicy.maySelect(speaker, offered, offered, call, null))
        assertFalse(CallAudioRoutePolicy.maySelect(wired, offered, offered + wired, call, call))
    }

    @Test fun compoundRouteIsNotAnExtraPickerItem() {
        assertEquals(
            listOf(earpiece, wired),
            CallAudioRoutePolicy.pickerRoutes(listOf(earpiece, CallAudioState.ROUTE_WIRED_OR_EARPIECE, wired, wired))
        )
    }
}
