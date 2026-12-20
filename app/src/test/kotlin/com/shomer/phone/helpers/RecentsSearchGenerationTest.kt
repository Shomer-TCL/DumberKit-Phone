package com.shomer.phone.helpers

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentsSearchGenerationTest {
    @Test fun newerSearchWinsEvenWhenTheOlderWorkerFinishesLast() {
        val generation = RecentsSearchGeneration()
        val first = generation.begin()
        val newest = generation.begin()
        assertTrue(generation.isCurrent(newest))
        assertFalse(generation.isCurrent(first))
    }

    @Test fun clearingOrLeavingSearchInvalidatesItsResult() {
        val generation = RecentsSearchGeneration()
        val old = generation.begin()
        generation.invalidate()
        assertFalse(generation.isCurrent(old))

        val reopened = generation.begin()
        assertTrue(generation.isCurrent(reopened))
        assertFalse(generation.isCurrent(old))
    }
}
