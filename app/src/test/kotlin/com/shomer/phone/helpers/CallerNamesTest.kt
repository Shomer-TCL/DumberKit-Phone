package com.shomer.phone.helpers

import org.fossify.commons.models.PhoneNumber
import org.fossify.commons.models.contacts.Contact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallerNamesTest {
    /** Worst case for a phone without SIM and network: E.164 formatting knows only numbers that already have a +. */
    private fun key(number: String, homeCountry: String = "") = CallHistoryPolicy.nameKey(number, homeCountry) { raw ->
        CallHistoryPolicy.exactNumber(raw) { value -> value.takeIf { it.startsWith("+") }?.let { "+" + it.filter(Char::isDigit) } }
    }

    private fun contact(id: Int, name: String, vararg numbers: String) = Contact(id, firstName = name, contactId = id,
        phoneNumbers = numbers.mapTo(ArrayList()) { PhoneNumber(it, 2, "", it) })

    private fun callers(vararg contacts: Contact) = CallerNames(contacts.toList()) { key(it) }

    private val formats = listOf("+12025550141", "12025550141", "2025550141", "(202) 555-0141", "202.555.0141",
        "+1 (202) 555-0141", "1-202-555-0141", "tel:+12025550141")

    @Test fun everyOlderCallGetsTheNameHoweverTheNumbersAreWritten() {
        formats.forEach { saved ->
            val callers = callers(contact(1, "Anna", saved), contact(2, "Other", "2025550142"))
            formats.forEach { called -> assertEquals("$called saved as $saved", "Anna", callers.name(called)) }
        }
    }

    @Test fun plusOneIsImpliedOnlyAtHomeOrWhenTheCountryIsUnknown() {
        listOf("", "US", "us", "CA").forEach { assertEquals(key("+12025550141", it), key("202-555-0141", it)) }
        assertNotEquals(key("+12025550141", "IL"), key("2025550141", "IL"))
        assertNotEquals(key("+442025550141"), key("+12025550141"))
        assertNotEquals(key("+2025550141"), key("2025550141"))
        assertNotEquals(key("2025550141,5"), key("2025550141"))
        assertNotEquals(key("5550141"), key("2025550141"))
    }

    @Test fun contactSavedTwiceStillNamesItsCalls() {
        val callers = callers(contact(1, "Anna Levi", "2025550141"), contact(2, " anna  levi", "+12025550141"))
        assertEquals("Anna Levi", callers.name("(202) 555-0141"))
        assertEquals(1, callers.contact("2025550141")?.id)
    }

    @Test fun numberSharedByDifferentPeopleShowsTheirNamesButPicksNobody() {
        val two = callers(contact(1, "Anna", "2025550141"), contact(2, "Boris", "2025550141"))
        assertEquals("Anna / Boris", two.name("+12025550141"))
        assertNull(two.contact("+12025550141"))
        val three = callers(contact(1, "Anna", "2025550141"), contact(2, "Boris", "2025550141"), contact(3, "Chaim", "2025550141"))
        assertEquals("Anna / Boris / ...", three.name("+12025550141"))
    }

    @Test fun oneContactWithTheNumberTwiceIsOneContact() {
        val anna = contact(1, "Anna", "2025550141", "+12025550141")
        assertEquals("Anna", callers(anna).name("2025550141"))
        assertEquals("2025550141", callers(anna).entry(anna, "+12025550141")?.value)
    }

    @Test fun fullMatchNormalizesLookupOnceAndKeepsSharedNumberAmbiguity() {
        var calls = 0
        val first = contact(1, "First", "2025550141")
        val second = contact(2, "Second", "2025550142")
        val matcher = CallerNames(listOf(first, second)) { calls++; key(it) }
        assertEquals(2, calls) // each distinct saved spelling normalized at index construction
        calls = 0
        val match = matcher.match("+12025550141")
        assertEquals("First", match.name)
        assertEquals(first, match.contact)
        assertEquals("2025550141", match.entry?.value)
        assertEquals(1, calls) // normalize only the incoming lookup; saved phone key is indexed
        val shared = callers(first, contact(3, "Other", "2025550141")).match("+12025550141")
        assertEquals("First / Other", shared.name)
        assertNull(shared.contact)
        assertNull(shared.entry)
        assertNull(matcher.match("2025550199").name)
    }

    @Test fun unknownNumbersHaveNoName() {
        assertNull(callers(contact(1, "Anna", "2025550141")).name("2025550199"))
        assertNull(callers().contact("2025550141"))
    }
}
