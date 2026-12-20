package com.shomer.phone.helpers

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class DialpadPressTest {
    private val key = OpeningDigitKey(KeyEvent.KEYCODE_1, 4, 81, 1, 2_000L)
    private fun DialpadPress.done(
        identity: OpeningDigitKey = key, eventTime: Long = 2_650L, now: Long = eventTime,
        text: String = "1", active: Boolean = true, canceled: Boolean = false
    ) = release(identity, eventTime, now, text, active, canceled, minimumAge = 500L)

    @Test fun longPressOnlyCommitsOnceOnTimelyMatchingRelease() {
        val press = DialpadPress()
        press.begin(key, key.downTime, "1")
        assertFalse(press.done(key.copy(deviceId = 7)))
        assertTrue(press.done())
        assertFalse(press.done())
    }

    @Test fun shortCanceledEditedMovedAndLateReleasesDoNotCommit() {
        for (arg in 0..5) {
            val press = DialpadPress()
            press.begin(key, key.downTime, "1")
            val commit = when (arg) {
                0 -> press.done(eventTime = 2_099)
                1 -> press.done(canceled = true)
                2 -> press.done(text = "12")
                3 -> press.done(active = false)
                4 -> press.done(now = 4_000)
                else -> { press.cancel(); press.done() }
            }
            assertFalse(commit)
            assertFalse(press.done())
        }
    }

    @Test fun knownNonphysicalIdentityDoesNotAuthorizeHeldShortcut() {
        val virtual = key.copy(deviceId = -1)
        val press = DialpadPress()
        press.begin(virtual, virtual.downTime, "1")
        assertFalse(press.done(virtual))
    }
}
