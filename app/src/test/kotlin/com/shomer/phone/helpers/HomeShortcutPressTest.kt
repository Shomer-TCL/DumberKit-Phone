package com.shomer.phone.helpers

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class HomeShortcutPressTest {
    private val key = OpeningDigitKey(KeyEvent.KEYCODE_MENU, 4, 81, 1, 2_000L)

    private fun HomeShortcutPress<String>.up(identity: OpeningDigitKey = key,
        action: String = "menu", focused: Boolean = true, canceled: Boolean = false,
        eventTime: Long = 2_200L, now: Long = eventTime
    ) = release(identity, eventTime, now, action, focused, canceled)

    @Test fun orphanReleaseCannotOpenMenuLettersOrDialpad() {
        val press = HomeShortcutPress<String>()
        for ((code, action) in listOf(KeyEvent.KEYCODE_MENU to "menu",
            KeyEvent.KEYCODE_STAR to "letters", KeyEvent.KEYCODE_SOFT_RIGHT to "dial")) {
            assertFalse(press.up(key.copy(keyCode = code), action))
        }
    }

    @Test fun exactHardwarePairCommitsOnceAndDoesNotAcceptAnotherDeviceOrScanCode() {
        val press = HomeShortcutPress<String>()
        press.arm(key, key.downTime, "menu", true, false)
        assertFalse(press.up(key.copy(deviceId = 5)))
        assertFalse(press.up(key.copy(scanCode = 80)))
        assertFalse(press.up(key.copy(source = 7)))
        assertFalse(press.up(key.copy(downTime = key.downTime + 1)))
        assertTrue(press.up())
        assertFalse(press.up())
    }

    @Test fun modalPauseNavigationAndCanceledOrStaleReleasesCannotOpenAShortcut() {
        for (scenario in 0..5) {
            val press = HomeShortcutPress<String>()
            press.arm(key, key.downTime, "menu", true, false)
            val allowed = when (scenario) {
                0 -> { press.reset(); press.up() }
                1 -> press.up(focused = false)
                2 -> press.up(canceled = true)
                3 -> press.up(action = "other-tab-menu")
                4 -> press.up(now = 3_451L)
                else -> press.up(eventTime = key.downTime - 1)
            }
            assertFalse(allowed)
            assertFalse(press.up())
        }
    }

    @Test fun aReboundPickerTargetConsumesButDoesNotCommitTheOldRelease() {
        data class Row(val position: Int, val queryRevision: Long, val origin: String)
        val press = HomeShortcutPress<Row>()
        val center = key.copy(keyCode = KeyEvent.KEYCODE_DPAD_CENTER)
        val before = Row(0, 1, "search results")
        press.arm(center, center.downTime, before, true, false)
        assertFalse(press.owns(center.copy(deviceId = center.deviceId + 1)))
        assertTrue(press.owns(center))
        assertFalse(press.release(center, 2_200L, 2_200L, before.copy(queryRevision = 2), true, false))
        assertFalse(press.owns(center))
        press.arm(center, center.downTime, before, true, false)
        assertFalse(press.release(center, 2_200L, 2_200L, before.copy(origin = "search input"), true, false))
        press.arm(center, center.downTime, before, true, false)
        assertTrue(press.release(center, 2_200L, 2_200L, before, true, false))
    }

    @Test fun callEndingWhileRightSoftkeyHeldDoesNotOpenTheDialpad() {
        val right = key.copy(keyCode = KeyEvent.KEYCODE_SOFT_RIGHT)
        val press = HomeShortcutPress<String>()
        press.arm(right, right.downTime, "return-to-call", true, false)
        assertFalse(press.up(right, "dial"))
        assertFalse(press.up(right, "return-to-call"))
        press.arm(right, right.downTime, "dial", true, false)
        assertTrue(press.up(right, "dial"))
    }

    @Test fun pickerLeftUsesOneActivePairAndCannotActAfterItsSearchRevisionChanges() {
        val left = key.copy(keyCode = KeyEvent.KEYCODE_SOFT_LEFT)
        val press = HomeShortcutPress<String>()
        assertFalse(press.up(left, "picker-back:search:7"))
        press.arm(left, left.downTime, "picker-back:search:7", true, false)
        assertFalse(press.up(left, "picker-back:list:8"))
        press.arm(left, left.downTime, "picker-back:list:8", true, false)
        assertTrue(press.up(left, "picker-back:list:8"))
        assertFalse(press.up(left, "picker-back:list:8"))
    }
    @Test fun visibleTabsCancelRequiresAFreshLeftAfterTheWindowLosesFocus() {
        val left = key.copy(keyCode = KeyEvent.KEYCODE_SOFT_LEFT)
        val press = HomeShortcutPress<Unit>()
        fun cancel(active: Boolean = true, canceled: Boolean = false) =
            press.release(left, 2_200L, 2_200L, Unit, active, canceled)
        assertFalse(cancel())
        press.arm(left, left.downTime, Unit, true, false)
        press.reset() // The owned dialog lost focus, then regained it before Left was released.
        assertFalse(cancel())
        press.arm(left, left.downTime, Unit, true, false)
        assertFalse(cancel(canceled = true))
        press.arm(left, left.downTime, Unit, true, false)
        assertTrue(cancel())
        assertFalse(cancel())
    }
}
