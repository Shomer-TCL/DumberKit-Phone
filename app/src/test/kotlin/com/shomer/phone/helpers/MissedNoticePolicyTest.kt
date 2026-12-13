package com.shomer.phone.helpers

import org.junit.Assert.*
import org.junit.Test

class MissedNoticePolicyTest {
    @Test fun delayedLookupCannotPublishAfterClearOrAnotherMiss() {
        var n = 0
        val policy = MissedNoticePolicy { (++n).toString() }
        val first = checkNotNull(policy.receive(1, "111"))
        val newest = checkNotNull(policy.receive(1, "222"))
        assertFalse(policy.isCurrent(first))
        assertFalse(policy.dismiss(first.key))
        assertNull(policy.takeDestination(first.key))
        assertTrue(policy.isCurrent(newest))
        assertNull(policy.receive(0, null))
        assertFalse(policy.isCurrent(newest))
        assertNull(policy.takeDestination(newest.key))
    }

    @Test fun exactSingleCallActionIsOneShotAndNeverUsesAggregatedNumber() {
        var n = 0
        val policy = MissedNoticePolicy { (++n).toString() }
        val summary = checkNotNull(policy.receive(2, "111"))
        assertNull(policy.takeDestination(summary.key))
        val single = checkNotNull(policy.receive(1, "222"))
        assertEquals("222", policy.takeDestination(single.key))
        assertNull(policy.takeDestination(single.key))
        assertTrue(policy.dismiss(single.key))
        assertFalse(policy.isCurrent(single))
    }
}
