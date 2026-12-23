package com.shomer.phone.helpers

import org.fossify.commons.helpers.SMT_PRIVATE
import org.fossify.commons.helpers.SORT_BY_FIRST_NAME
import org.fossify.commons.models.PhoneNumber
import org.fossify.commons.models.contacts.Address
import org.fossify.commons.models.contacts.Contact
import org.fossify.commons.models.contacts.ContactSource
import org.fossify.commons.models.contacts.Email
import org.fossify.commons.models.contacts.Event
import org.fossify.commons.models.contacts.Group
import org.fossify.commons.models.contacts.IM
import org.fossify.commons.models.contacts.Organization
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LocalContactSourceTest {
    // What Commons 6.1.6 lists on the TCL Flip 2: the MediaTek provider's settings row, then the private store.
    private val mtkPhone = ContactSource("Phone", "Local Phone Account", "Phone")
    private val private = ContactSource(SMT_PRIVATE, SMT_PRIVATE, "Phone storage (not visible by other apps)")
    private val commonsOnMtk = listOf(mtkPhone, private)

    @Before fun sortByFirstName() {
        Contact.sorting = SORT_BY_FIRST_NAME
        Contact.startWithSurname = false
    }

    private fun contact(id: Int, first: String, source: String, number: String? = "2025550100", contactId: Int = id) =
        Contact(id, firstName = first, source = source, contactId = contactId,
            phoneNumbers = if (number == null) arrayListOf() else arrayListOf(PhoneNumber(number, 2, "", number)))

    @Test fun accountLessPhonebookIsAddedBeforeThePrivateStoreWhenCommonsLeavesItOut() {
        val sources = LocalContactSource.withLocal(commonsOnMtk, hasLocalRows = true, label = "Phone storage")
        assertEquals(listOf("Phone", "", SMT_PRIVATE), sources.map { it.name })
        assertTrue(LocalContactSource.isLocal(sources[1]))
        assertEquals(LocalContactSource.IDENTIFIER, sources[1].getFullIdentifier())
    }

    @Test fun nothingIsAddedWithoutAccountLessRowsOrWhenCommonsAlreadyListsIt() {
        assertEquals(commonsOnMtk, LocalContactSource.withLocal(commonsOnMtk, hasLocalRows = false, label = "x"))
        val aosp = listOf(ContactSource("", "", "Phone storage"), private)
        assertEquals(aosp, LocalContactSource.withLocal(aosp, hasLocalRows = true, label = "x"))
    }

    @Test fun accountLessSourceIsVisibleUnlessTheUserHidesIt() {
        val sources = LocalContactSource.withLocal(commonsOnMtk, true, "Phone storage")
        assertTrue("" in LocalContactSource.visibleNames(sources, emptySet()))
        assertFalse("" in LocalContactSource.visibleNames(sources, setOf(LocalContactSource.IDENTIFIER)))
        assertTrue("Phone" in LocalContactSource.visibleNames(sources, setOf(LocalContactSource.IDENTIFIER)))
    }

    @Test fun importedAccountLessContactsAreShownMergedAndSorted() {
        val visible = LocalContactSource.visibleNames(LocalContactSource.withLocal(commonsOnMtk, true, "Phone storage"), emptySet()).toSet()
        val imported = (1..60).map { contact(it, "Imported%02d".format(61 - it), "") }
        val hidden = contact(100, "Elsewhere", "someone@example.com")
        val noNumber = contact(101, "NoNumber", "", number = null)
        val duplicate = contact(102, "Imported05", "Phone")
        val rows = LocalContactSource.shown(imported + hidden + noNumber + duplicate, visible, onlyWithNumbers = true, mergeDuplicates = true)
        assertEquals(60, rows.size)
        assertEquals((1..60).map { "Imported%02d".format(it) }, rows.map { it.firstName })
        assertFalse(rows.any { it.id == 100 || it.id == 101 })

        val unmerged = LocalContactSource.shown(imported + noNumber + duplicate, visible, onlyWithNumbers = false, mergeDuplicates = false)
        assertEquals(62, unmerged.size)
        assertEquals(unmerged.sorted(), unmerged)
    }

    @Test fun starredAccountLessContactsStayStarredForFavorites() {
        val visible = setOf("", "Phone", SMT_PRIVATE)
        val starred = contact(1, "Starred", "").apply { this.starred = 1 }
        val plain = contact(2, "Plain", "")
        val favorites = LocalContactSource.shown(listOf(starred, plain), visible, onlyWithNumbers = true, mergeDuplicates = true)
            .filter { it.starred == 1 }
        assertEquals(listOf(1), favorites.map { it.id })
    }

    @Test fun withoutTheFixCommonsVisibleNamesHideEveryAccountLessContact() {
        // The bug: Commons' own visible names on the Flip 2 lack "", so every imported row is dropped.
        val commonsVisible = LocalContactSource.visibleNames(commonsOnMtk, emptySet()).toSet()
        val imported = (1..5).map { contact(it, "Imported$it", "") }
        assertTrue(LocalContactSource.shown(imported, commonsVisible, onlyWithNumbers = false, mergeDuplicates = true).isEmpty())
    }

    @Test fun hiddenAccountLessSourceDropsItsContacts() {
        val sources = LocalContactSource.withLocal(commonsOnMtk, true, "Phone storage")
        val visible = LocalContactSource.visibleNames(sources, setOf(LocalContactSource.IDENTIFIER)).toSet()
        val rows = LocalContactSource.shown(listOf(contact(1, "Local", ""), contact(2, "Mtk", "Phone")), visible,
            onlyWithNumbers = true, mergeDuplicates = true)
        assertEquals(listOf(2), rows.map { it.id })
    }

    @Test fun mergedRowKeepsGroupsOfItsAggregate() {
        val visible = setOf("")
        val family = arrayListOf(Group(7L, "Family"))
        val first = contact(1, "Same", "", contactId = 5).apply { groups = family }
        val longer = contact(2, "Same", "", contactId = 5).apply { mimetype = "longer row wins the merge" }
        val row = LocalContactSource.shown(listOf(first, longer), visible, onlyWithNumbers = false, mergeDuplicates = true).single()
        assertEquals(2, row.id)
        assertEquals(family, row.groups)
    }

    private fun row(rawId: Int, mimetype: String, vararg data: String?, primary: Boolean = false) =
        LocalContactSource.DetailRow(rawId, "vnd.android.cursor.item/$mimetype", primary, data.toList())

    @Test fun accountLessContactsGetTheDetailsCommonsLeavesOut() {
        val full = contact(1, "Full", "", number = null)
        val empty = contact(2, "Empty", "", number = null)
        LocalContactSource.fillDetails(
            listOf(full, empty),
            listOf(
                row(1, "phone_v2", "(202) 555-0101", "2", null, "+12025550101", primary = true),
                row(1, "phone_v2", "202-555-0102", "0", "Shop", null),
                row(1, "email_v2", "full@example.com", "1", null),
                row(1, "postal-address_v2", "1 Main St, Monsey", "1", null, "1 Main St", "PO 5", "Hill", "Monsey", "NY", "10952", "USA"),
                row(1, "im", "handle", null, null, null, "-1", "Chat"),
                row(1, "contact_event", "2001-02-03", "3"),
                row(1, "note", "Ring twice"),
                row(1, "nickname", "Fully"),
                row(1, "organization", "Bakery", null, null, "Baker"),
                row(1, "website", "example.com"),
                row(1, "group_membership", "7"),
                row(1, "group_membership", "8"),
                row(1, "phone_v2", null, "2"),
                row(99, "phone_v2", "2025550199", "2"),
            ),
            mapOf(7L to "Family"),
        ) { it.filter(Char::isDigit) }

        assertEquals(listOf(PhoneNumber("(202) 555-0101", 2, "", "+12025550101", true),
            PhoneNumber("202-555-0102", 0, "Shop", "2025550102", false)), full.phoneNumbers)
        assertEquals(listOf(Email("full@example.com", 1, "")), full.emails)
        assertEquals(listOf(Address("1 Main St, Monsey", 1, "", "USA", "NY", "Monsey", "10952", "PO 5", "1 Main St", "Hill")), full.addresses)
        assertEquals(listOf(IM("handle", -1, "Chat")), full.IMs)
        assertEquals(listOf(Event("2001-02-03", 3)), full.events)
        assertEquals("Ring twice", full.notes)
        assertEquals("Fully", full.nickname)
        assertEquals(Organization("Bakery", "Baker"), full.organization)
        assertEquals(listOf("example.com"), full.websites)
        assertEquals(listOf(Group(7L, "Family")), full.groups)
        assertTrue(empty.phoneNumbers.isEmpty())
        assertEquals(listOf(full), LocalContactSource.shown(listOf(full, empty), setOf(""), onlyWithNumbers = true, mergeDuplicates = true))
    }
}
