package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactSourceSelectionTest {
    private val first = "synthetic:first-provider"
    private val second = "synthetic:second-provider"
    private val unavailable = "unavailable:third-provider"

    @Test fun sameAccountNameAcrossTwoProvidersRemainsTwoChoices() {
        val ignored = setOf(second, unavailable)
        val selection = ContactSourceSelection(listOf(first, second), ignored)
        assertTrue(selection.isVisible(first))
        assertFalse(selection.isVisible(second))
        assertEquals(ignored, selection.applyTo(ignored))
        assertTrue(selection.toggle(first))
        assertEquals(ignored + first, selection.applyTo(ignored))
    }

    @Test fun editsOnlyApplyToChangedFullIdentifiersAndKeepUnavailableSourcesHidden() {
        val selection = ContactSourceSelection(listOf(first, second), setOf(second, unavailable))
        assertTrue(selection.toggle(second))
        assertFalse(selection.toggle(unavailable))
        val current = setOf(first, second, unavailable, "newly-hidden:fourth-provider")
        assertEquals(current - second, selection.applyTo(current))
    }

    @Test fun togglingBackOrDuplicateRowsNeverCommitsAnUntouchedSelection() {
        val selection = ContactSourceSelection(listOf(first, "private", "private"), setOf("private"))
        assertTrue(selection.toggle("private"))
        assertTrue(selection.isVisible("private"))
        assertTrue(selection.toggle("private"))
        assertFalse(selection.isVisible("private"))
        assertEquals(setOf(first), selection.applyTo(setOf(first)))
    }
}
