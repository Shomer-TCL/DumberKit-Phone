package com.shomer.phone.helpers

import android.provider.CallLog.Calls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HistoryRowStateTest {
    @Test fun spokenStateDoesNotConflateRejectedWithMissedOrChangeDirection() {
        assertEquals(HistoryRowState.INCOMING, HistoryRowState.fromCallType(Calls.INCOMING_TYPE))
        assertEquals(HistoryRowState.OUTGOING, HistoryRowState.fromCallType(Calls.OUTGOING_TYPE))
        assertEquals(HistoryRowState.MISSED, HistoryRowState.fromCallType(Calls.MISSED_TYPE))
        assertEquals(HistoryRowState.REJECTED, HistoryRowState.fromCallType(Calls.REJECTED_TYPE))
    }

    @Test fun unrecognizedAndOtherProviderTypesDoNotGetABorrowedLabel() {
        for (type in listOf(Calls.VOICEMAIL_TYPE, Calls.BLOCKED_TYPE, Calls.ANSWERED_EXTERNALLY_TYPE, -1)) {
            assertNull(HistoryRowState.fromCallType(type))
        }
    }
}
