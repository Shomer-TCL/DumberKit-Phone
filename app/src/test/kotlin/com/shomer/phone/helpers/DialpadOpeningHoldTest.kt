package com.shomer.phone.helpers

import android.view.KeyEvent
import com.shomer.phone.helpers.DialpadOpeningHold.Decision
import org.junit.Assert.*
import org.junit.Test

class DialpadOpeningHoldTest {
    private val first = OpeningDigitKey(KeyEvent.KEYCODE_1, 3, 2, 257, 1_000)
    private val second = first.copy(keyCode = KeyEvent.KEYCODE_0, scanCode = 11)
    private val hold = DialpadOpeningHold()

    private fun event(
        key: OpeningDigitKey = first,
        action: Int = KeyEvent.ACTION_UP,
        repeat: Int = 0,
        canceled: Boolean = false,
        at: Long = 1_600,
        seenAt: Long = at,
        text: String = "1",
        focused: Boolean = true
    ) = hold.onKey(key, action, repeat, canceled, at, seenAt, 500, text, focused)

    @Test fun onlyMatchingOneUseTokenArmsTheSeededNumber() {
        val handoff = DialpadOpeningHandoff { "launch-token" }
        assertNull(handoff.claim("launch-token", "1", 1_200))
        val token = handoff.offer(first, 1_000)
        assertNull(handoff.claim("foreign-token", "1", 1_200))
        assertEquals(first, handoff.claim(token, "1", 1_200))
        assertNull(handoff.claim(token, "1", 1_200))

        handoff.offer(first, 1_000)
        assertNull(handoff.claim(token, "2", 1_200))
        assertNull(handoff.claim(token, "1", 1_200))
        handoff.offer(first, 1_000)
        assertNull(handoff.claim(token, "1", 10_000))
        assertNull(handoff.offer(first.copy(deviceId = -1), 1_000))
    }

    @Test fun shortReleaseStaysOneDigitAndLateRepeatDoesNothing() {
        hold.arm(first)
        assertEquals(Decision.CONSUME, event(action = KeyEvent.ACTION_DOWN, repeat = 1, at = 1_200))
        assertEquals(Decision.CONSUME, event(at = 1_499))
        assertEquals(Decision.PASS, event(at = 1_800))
    }

    @Test fun onlyMatchingPhysicalReleaseCommitsTheHoldOnce() {
        hold.arm(first)
        assertEquals(Decision.CONSUME, event(action = KeyEvent.ACTION_DOWN, repeat = 1))
        assertEquals(Decision.CONSUME, event(action = KeyEvent.ACTION_DOWN, repeat = 2, at = 1_700))
        assertEquals(Decision.COMMIT_HOLD, event(at = 1_900))
        assertEquals(Decision.PASS, event(at = 1_900))

        hold.arm(second)
        assertEquals(Decision.COMMIT_HOLD, event(key = second, text = "0"))
    }

    @Test fun cancellationAndStalenessNeverCommit() {
        hold.arm(first)
        assertEquals(Decision.CONSUME, event(canceled = true))
        assertEquals(Decision.PASS, event())
        hold.arm(first)
        assertEquals(Decision.CONSUME, event(focused = false))
        hold.arm(first)
        assertEquals(Decision.CONSUME, event(text = "11"))
        hold.arm(first)
        assertEquals(Decision.CONSUME, event(at = 10_400))
        hold.arm(first)
        assertEquals(Decision.CONSUME, event(seenAt = 3_000))
    }

    @Test fun anotherKeyOrAnUnrelatedReleaseCannotCompleteThePress() {
        hold.arm(first)
        assertEquals(Decision.PASS, event(key = second, action = KeyEvent.ACTION_DOWN))
        assertEquals(Decision.PASS, event())
        hold.arm(first)
        assertEquals(Decision.PASS, event(key = first.copy(deviceId = 7)))
        assertEquals(Decision.PASS, event())
        hold.arm(first)
        hold.cancel()
        assertEquals(Decision.PASS, event())
    }
}
