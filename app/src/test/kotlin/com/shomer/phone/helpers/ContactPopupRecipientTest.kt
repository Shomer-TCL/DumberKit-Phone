package com.shomer.phone.helpers

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactPopupRecipientTest {
    private data class Contact(val rawId: Int, val source: String)

    @Test fun overlappingRawIdsDoNotKeepAnotherProviderPopupAlive() {
        val native = Contact(40, "native")
        val private = Contact(40, "private")
        val target = ContactPopupRecipient(private)
        assertTrue(target.isCurrent(listOf(native, private)))
        assertFalse(target.isCurrent(listOf(native)))
    }

    @Test fun reorderingRetainsTheActualRowButReplacementCannotOwnItsNumberPicker() {
        val clicked = Contact(40, "private")
        val other = Contact(10, "native")
        val target = ContactPopupRecipient(clicked)
        assertTrue(target.isCurrent(listOf(other, clicked)))
        assertFalse(target.isCurrent(listOf(other, clicked.copy())))
    }
}
