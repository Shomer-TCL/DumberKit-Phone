package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BlockedListFocusTest {
    private val anchor = BlockedListFocus(42L, priorPosition = 2)

    @Test fun cancellingRestoresTheSameRowEvenAfterTheProviderReordersIt() {
        assertEquals(2, anchor.restore(listOf(10L, 20L, 42L, 50L)) { it })
        assertEquals(3, anchor.restore(listOf(5L, 10L, 20L, 42L, 50L)) { it })
        assertEquals(0, anchor.restore(listOf(42L, 10L, 20L)) { it })
    }

    @Test fun anAbsentRowRestoresTheNearestValidPosition() {
        assertEquals(2, anchor.restore(listOf(10L, 20L, 50L)) { it })
        assertEquals(1, anchor.restore(listOf(10L, 20L)) { it })
    }

    @Test fun anEmptyListHasNoBlockedNumberToFocus() {
        assertNull(anchor.restore(emptyList<Long>()) { it })
    }
}
