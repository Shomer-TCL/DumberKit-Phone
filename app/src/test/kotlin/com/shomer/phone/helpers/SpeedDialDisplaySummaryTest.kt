package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeedDialDisplaySummaryTest {
    private val number = "+1 202 555 0101"

    @Test fun namedSlotKeepsTheNameTypeAndVerbatimNumber() {
        assertEquals("Example - Work\n$number", speedDialDisplaySummary("Example", "Work", number))
    }

    @Test fun unnamedOrRepeatedNumberShowsOnlyTheNumber() {
        assertEquals(number, speedDialDisplaySummary("", null, number))
        assertEquals(number, speedDialDisplaySummary("  ", " ", number))
        assertEquals(number, speedDialDisplaySummary(number, null, number))
    }

    @Test fun namelessSlotWithTypeHasNoDanglingSeparatorOrEmptyLine() {
        assertEquals("Work\n$number", speedDialDisplaySummary("", "Work", number))
    }
}
