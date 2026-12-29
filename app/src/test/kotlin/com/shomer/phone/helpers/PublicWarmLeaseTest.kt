package com.shomer.phone.helpers

import org.junit.Assert.*
import org.junit.Test

class PublicWarmLeaseTest {
    @Test fun authorizationEndsAtFixedProviderProofDeadlineEvenIfFlightIsStillPending() {
        val lease = PublicWarmLease(4, 100L)
        assertTrue(lease.active(100L, 4))
        assertTrue(lease.active(3099L, 4))
        assertFalse(lease.active(3100L, 4))
        assertFalse(lease.active(30_000L, 4))
        assertFalse(lease.active(99L, 4))
        assertFalse(lease.active(500L, 5))
        assertFalse(PublicWarmLease(4, 0).active(500L, 4))
    }
}
