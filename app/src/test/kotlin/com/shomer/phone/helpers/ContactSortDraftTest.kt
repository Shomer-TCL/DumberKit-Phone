package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactSortDraftTest {
    private val firstName = 8
    private val surname = 16
    private val descending = 32
    private val custom = 64

    @Test fun openingManualFavoritesKeepsPreviousRegularDescendingChoice() {
        val draft = ContactSortDraft(surname or descending, custom, descending, true, true)
        assertEquals(custom, draft.selectedField)
        assertTrue(draft.descending)
        assertEquals(ContactSortDraft.Selection(surname or descending, false), draft.select(surname, draft.descending))
    }

    @Test fun selectingCustomDoesNotOverwriteTheStoredRegularSort() {
        val draft = ContactSortDraft(firstName, custom, descending, true, false)
        assertEquals(firstName, draft.selectedField)
        assertFalse(draft.descending)
        assertEquals(ContactSortDraft.Selection(null, true), draft.select(custom, true))
    }

    @Test fun contactsSortDoesNotChangeFavoritesManualFlag() {
        val draft = ContactSortDraft(surname or descending, custom, descending, false, true)
        assertEquals(surname, draft.selectedField)
        assertTrue(draft.descending)
        assertEquals(ContactSortDraft.Selection(firstName, null), draft.select(firstName, false))
        assertEquals(ContactSortDraft.Selection(null, null), draft.select(custom, false))
    }
}
