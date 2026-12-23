package com.shomer.phone.helpers

import org.junit.Assert.*
import org.junit.Test

class MissedNoticePolicyTest {
    @Test fun delayedLookupCannotPublishAfterClearOrAnotherMiss() {
        var n = 0
        val policy = MissedNoticePolicy { (++n).toString() }
        val first = refined(policy, 1, "111")
        val newest = refined(policy, 1, "222")
        assertFalse(policy.isCurrent(first))
        assertFalse(policy.dismiss(first.key))
        assertNull(policy.takeDestination(first.key))
        assertTrue(policy.isCurrent(newest))
        assertNull(policy.receive(0))
        assertFalse(policy.isCurrent(newest))
        assertNull(policy.takeDestination(newest.key))
    }

    @Test fun exactSingleCallActionIsOneShotAndNeverUsesAggregatedNumber() {
        var n = 0
        val policy = MissedNoticePolicy { (++n).toString() }
        val summary = refined(policy, 2, "111")
        assertNull(policy.takeDestination(summary.key))
        val single = refined(policy, 1, "222")
        assertEquals("222", policy.takeDestination(single.key))
        assertNull(policy.takeDestination(single.key))
        assertTrue(policy.dismiss(single.key))
        assertFalse(policy.isCurrent(single))
    }

    @Test fun aLateReadOfAnOldCardChangesNothing() {
        var n = 0
        val policy = MissedNoticePolicy { (++n).toString() }
        val old = checkNotNull(policy.receive(1))
        val new = checkNotNull(policy.receive(2))
        assertNull(policy.refine(old.key, 1, "111"))
        assertEquals(new.key, policy.currentKey)
        assertEquals(2, policy.refine(new.key, 2, null)?.count)
    }

    private fun refined(policy: MissedNoticePolicy, count: Int, number: String?) =
        checkNotNull(policy.refine(checkNotNull(policy.receive(count)).key, count, number))
}
