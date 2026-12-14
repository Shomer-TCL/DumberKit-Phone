package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoicemailListFocusTest {
    @Test fun freshlyInsertedMessageDoesNotTakeFocusFromOriginalMessage() {
        assertEquals(0, VoicemailListFocus.restoredIndex(listOf(42L, 21L), 42L) { it })
        assertEquals(1, VoicemailListFocus.restoredIndex(listOf(50L, 42L, 21L), 42L) { it })
    }

    @Test fun missingMessageOrInitialOpenUsesDefaultRatherThanAnotherMessage() {
        assertNull(VoicemailListFocus.restoredIndex(listOf(50L, 21L), 42L) { it })
        assertNull(VoicemailListFocus.restoredIndex(listOf(50L, 21L), null) { it })
    }
}
