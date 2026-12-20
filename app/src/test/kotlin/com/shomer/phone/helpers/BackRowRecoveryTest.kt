package com.shomer.phone.helpers

import org.junit.Assert.*
import org.junit.Test

class BackRowRecoveryTest {
    @Test fun nextBackCanLeaveIfRecyclerViewNeverReachesTheFirstRow() {
        val recovery = BackRowRecovery()
        assertTrue(recovery.handle(true) { true })
        assertFalse(recovery.handle(true) { error("Back must not enqueue another scroll") })
    }

    @Test fun refusedFocusDoesNotConsumeBack() {
        val recovery = BackRowRecovery()
        assertFalse(recovery.handle(true) { false })
        assertFalse(recovery.handle(false) { error("An empty/already focused list needs no recovery") })
    }

    @Test fun newNavigationCanChooseToReturnToFirstRowAgain() {
        val recovery = BackRowRecovery()
        assertTrue(recovery.handle(true) { true })
        recovery.reset()
        assertTrue(recovery.handle(true) { true })
        assertFalse(recovery.handle(false) { error("The row already has focus") })
        assertTrue(recovery.handle(true) { true })
    }
}
