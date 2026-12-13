package com.shomer.phone.helpers

import org.junit.Assert.*
import org.junit.Test

class CallPresentationTest {
    @Test fun aSurvivingOrReplacementCallNeverMatchesAnEndedScreenFinish() {
        val a = Any()
        val b = Any()
        val screen = CallPresentation<Any>()
        screen.update(a, null, 1)
        screen.update(null, null, null)
        val finish = screen.generation
        assertTrue(screen.matches(finish, null, null, null))
        screen.update(b, null, 2)
        assertFalse(screen.matches(finish, null, null, null))
        assertFalse(screen.matches(finish, b, null, 2))
    }

    @Test fun anyChangeInExactSecondaryOrStateInvalidatesItsOldModal() {
        val a = Any()
        val b = Any()
        val c = Any()
        val screen = CallPresentation<Any>()
        assertTrue(screen.update(a, b, 1))
        assertFalse(screen.update(a, b, 1))
        val modal = screen.generation
        assertTrue(screen.matches(modal, a, b, 1))
        assertFalse(screen.matches(modal, a, c, 1))
        assertFalse(screen.matches(modal, a, b, 2))
        assertTrue(screen.update(a, c, 1))
        assertTrue(screen.update(a, b, 1))
        assertFalse(screen.matches(modal, a, b, 1))
    }

    @Test fun optionCommandsRequireSameUncancelledPhysicalPressAndCall() {
        val key = InCallKeyPress()
        assertFalse(key.release(1, 10, 99, 2, canceled = false))
        key.arm(1, 10, 100, 1)
        assertFalse(key.release(1, 10, 100, 2, canceled = false))
        key.arm(1, 10, 101, 2)
        assertFalse(key.release(2, 10, 101, 2, canceled = false))
        assertTrue(key.release(1, 10, 101, 2, canceled = false))
        assertFalse(key.release(1, 10, 101, 2, canceled = false))
        key.arm(1, 10, 102, 2)
        assertFalse(key.release(1, 10, 102, 2, canceled = true))
        key.arm(1, 10, 103, 2)
        key.reset()
        assertFalse(key.release(1, 10, 103, 2, canceled = false))
    }
}
