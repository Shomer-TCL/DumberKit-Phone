package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Test

class DialpadNumberMatchTest {
    @Test fun uniqueExactMatchTakesPriorityOverAnotherNumbersSuffix() {
        assertEquals(1, DialpadNumberMatch.preferredIndex("555-0100", listOf("+1 (202) 555-0100", "5550100")))
    }

    @Test fun uniqueSuffixMatchesFormattedInternationalNumber() {
        assertEquals(0, DialpadNumberMatch.preferredIndex("5550100", listOf("+1 (202) 555-0100", "+1 (202) 555-0101")))
        assertEquals(0, DialpadNumberMatch.preferredIndex("٠١٠٠", listOf("+1 202 555 0100", "+1 202 555 0101")))
    }

    @Test fun ambiguousExactOrSuffixDoesNotPreselect() {
        assertEquals(-1, DialpadNumberMatch.preferredIndex("5550100", listOf("555-0100", "5550100")))
        assertEquals(-1, DialpadNumberMatch.preferredIndex("0100", listOf("555-0100", "666-0100")))
    }

    @Test fun blankUnmatchedAndSpecialInputDoNotPreselect() {
        val numbers = listOf("555-0100", "555-0101")
        assertEquals(-1, DialpadNumberMatch.preferredIndex("", numbers))
        assertEquals(-1, DialpadNumberMatch.preferredIndex("9999", numbers))
        assertEquals(-1, DialpadNumberMatch.preferredIndex("*#0100#", numbers))
    }
}
