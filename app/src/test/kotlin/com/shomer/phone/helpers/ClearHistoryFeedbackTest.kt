package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Test

class ClearHistoryFeedbackTest {
    @Test fun deniedClearDoesNotLookLikeAnEmptyHistory() {
        assertEquals(ClearHistoryFeedback.ACCESS_REQUIRED, ClearHistoryFeedback.from(true, 0, 0))
        assertEquals(ClearHistoryFeedback.VERIFIED, ClearHistoryFeedback.from(false, 0, 0))
    }

    @Test fun unknownRemainderDoesNotClaimEverythingWasCleared() {
        assertEquals(ClearHistoryFeedback.UNVERIFIED, ClearHistoryFeedback.from(false, 1, 0))
        assertEquals(ClearHistoryFeedback.PARTIAL, ClearHistoryFeedback.from(false, 1, 8))
        assertEquals(ClearHistoryFeedback.VERIFIED, ClearHistoryFeedback.from(false, 0, 8))
    }
}
