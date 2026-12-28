package com.shomer.phone.helpers

import org.junit.Assert.*
import org.junit.Test

class ContactProjectionEpochTest {
    @Test fun failureRevokesPublishedProjectionEvenWithoutRetainedSnapshotAndOnlyOnce() {
        val epoch = ContactProjectionEpoch()
        assertFalse(epoch.complete(0, available = true, sameSnapshot = false)!!.revokedPrevious)
        val lost = epoch.complete(0, available = false, sameSnapshot = false)!!
        assertTrue(lost.revokedPrevious)
        assertEquals(1L, lost.generation)
        assertEquals(0L, epoch.source)
        assertNull(epoch.complete(0, available = true, sameSnapshot = false)) // timed out result ignored
        assertFalse(epoch.complete(1, available = false, sameSnapshot = false)!!.revokedPrevious)
        assertEquals(1L, epoch.generation)
    }

    @Test fun freshUnretainedReplacementRevokesButExactSameRetainedSnapshotDoesNot() {
        val epoch = ContactProjectionEpoch()
        epoch.complete(0, available = true, sameSnapshot = false)
        assertFalse(epoch.complete(0, available = true, sameSnapshot = true)!!.revokedPrevious)
        assertTrue(epoch.complete(0, available = true, sameSnapshot = false)!!.revokedPrevious)
        assertEquals(1L, epoch.generation)
        assertEquals(0L, epoch.source)
        epoch.invalidate()
        assertEquals(2L, epoch.generation)
        assertEquals(1L, epoch.source)
        assertNull(epoch.complete(1, available = true, sameSnapshot = false))
    }
}
