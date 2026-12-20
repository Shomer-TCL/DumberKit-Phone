package com.shomer.phone.helpers

import org.junit.Assert.*
import org.junit.Test

class PageFocusHandoffTest {
    private val contactsWithoutSearch = PageFocusHandoff.State(1, 5, 8, false)

    @Test fun closedSearchLetterJumpWaitsForTheWindowAndFocusesOnlyOnce() {
        val handoff = PageFocusHandoff()
        var count = 0
        val request = handoff.schedule(contactsWithoutSearch) { count++ }
        assertNull(handoff.take(request, contactsWithoutSearch, false))
        assertSame(request, handoff.current)
        handoff.take(request, contactsWithoutSearch, true)?.invoke()
        assertEquals(1, count)
        assertNull(handoff.take(request, contactsWithoutSearch, true))
    }

    @Test fun freshNavigationOrSearchCannotResurrectAnOldJump() {
        val handoff = PageFocusHandoff()
        for (changed in listOf(contactsWithoutSearch.copy(page = 0),
            contactsWithoutSearch.copy(navigation = 6),
            contactsWithoutSearch.copy(searchSession = 9),
            contactsWithoutSearch.copy(searchOpen = true))) {
            val request = handoff.schedule(contactsWithoutSearch) { fail("stale jump") }
            assertNull(handoff.take(request, changed, true))
            assertNull(handoff.current)
        }
    }

    @Test fun oldPostedCallbackCannotConsumeNewRequest() {
        val handoff = PageFocusHandoff()
        val old = handoff.schedule(contactsWithoutSearch) { fail("stale jump") }
        val fresh = handoff.schedule(contactsWithoutSearch) {}
        assertNull(handoff.take(old, contactsWithoutSearch, true))
        assertSame(fresh, handoff.current)
        handoff.cancel()
        assertNull(handoff.take(fresh, contactsWithoutSearch, true))
    }
}
