package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Test

class CallBackListFocusTest {
    private val anchor = CallBackListFocus(42L, previousPosition = 2)

    @Test fun backFromActionsRestoresOriginalReminderEvenAfterListReorders() {
        assertEquals(2, anchor.restoredIndex(listOf(20L, 30L, 42L, 50L)) { it })
        assertEquals(3, anchor.restoredIndex(listOf(21L, 20L, 30L, 42L, 50L)) { it })
        assertEquals(0, anchor.restoredIndex(listOf(42L, 21L, 20L)) { it })
    }

    @Test fun removalFocusesNearbySurvivorInsteadOfResettingToTop() {
        assertEquals(2, anchor.restoredIndex(listOf(20L, 30L, 50L)) { it })
        assertEquals(1, anchor.restoredIndex(listOf(20L, 30L)) { it })
    }

    @Test fun noRemainingRowsMeansNoSelection() {
        assertEquals(-1, anchor.restoredIndex(emptyList<Long>()) { it })
    }
}
