package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArchivePageFocusTest {
    @Test fun aLoadedPageFocusesItsFirstRowOnlyOnce() {
        val focus = ArchivePageFocus()
        val request = focus.begin()
        assertEquals(ArchivePageFocus.Destination.FIRST_ROW, focus.take(request, hasRows = true, canRetry = false))
        assertNull(focus.take(request, hasRows = true, canRetry = false))
    }

    @Test fun failedOrEmptyLoadsOfferTheAvailableExitOrRetry() {
        val focus = ArchivePageFocus()
        assertEquals(ArchivePageFocus.Destination.RETRY, focus.take(focus.begin(), hasRows = false, canRetry = true))
        assertEquals(ArchivePageFocus.Destination.CLOSE, focus.take(focus.begin(), hasRows = false, canRetry = false))
    }

    @Test fun navigationDismissalOrALaterLoadCancelsOldFocus() {
        val focus = ArchivePageFocus()
        val old = focus.begin()
        focus.cancel()
        assertNull(focus.take(old, hasRows = true, canRetry = false))
        val current = focus.begin()
        assertNull(focus.take(old, hasRows = true, canRetry = false))
        assertEquals(ArchivePageFocus.Destination.FIRST_ROW, focus.take(current, hasRows = true, canRetry = false))
    }
}
