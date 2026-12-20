package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArchivePageActionTest {
    @Test fun initialAndLaterFailuresRetryTheExactFailedOffset() {
        assertEquals(ArchivePageAction.Retry(0), ArchivePageAction.afterLoad(0, null, true, 200))
        assertEquals(ArchivePageAction.Retry(400), ArchivePageAction.afterLoad(400, null, true, 200))
    }

    @Test fun onlyAConfirmedExtraRowAdvancesPagination() {
        assertEquals(ArchivePageAction.LoadMore(600), ArchivePageAction.afterLoad(400, 201, true, 200))
        assertNull(ArchivePageAction.afterLoad(400, 200, true, 200))
        assertNull(ArchivePageAction.afterLoad(400, 0, true, 200))
    }

    @Test fun deniedPhoneHistoryPermissionDoesNotOfferPagingOrRetry() {
        assertNull(ArchivePageAction.afterLoad(0, null, false, 200))
        assertNull(ArchivePageAction.afterLoad(0, 201, false, 200))
    }
}
