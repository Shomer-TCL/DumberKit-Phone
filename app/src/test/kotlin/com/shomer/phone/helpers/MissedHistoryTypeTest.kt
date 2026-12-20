package com.shomer.phone.helpers

import android.provider.CallLog.Calls
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MissedHistoryTypeTest {
    @Test fun filtersSameKindsAsRegularHistoryWithoutReclassifying() {
        assertTrue(isMissedHistoryType(Calls.MISSED_TYPE))
        assertTrue(isMissedHistoryType(Calls.REJECTED_TYPE))
        for (type in listOf(Calls.INCOMING_TYPE, Calls.OUTGOING_TYPE, Calls.VOICEMAIL_TYPE,
            Calls.BLOCKED_TYPE, Calls.ANSWERED_EXTERNALLY_TYPE, -1)) {
            assertFalse(isMissedHistoryType(type))
        }
    }
}
