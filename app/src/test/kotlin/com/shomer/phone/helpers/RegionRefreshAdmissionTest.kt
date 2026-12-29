package com.shomer.phone.helpers

import org.junit.Assert.*
import org.junit.Test

class RegionRefreshAdmissionTest {
    @Test fun oneImmediateRetryThenBoundedCooldownPreventsRegionChurnLoop() {
        val gate = RegionRefreshAdmission()
        assertTrue(gate.canLoad(100))
        assertTrue(gate.mismatch(100))
        assertTrue(gate.canLoad(200))
        assertFalse(gate.mismatch(200))
        assertFalse(gate.canLoad(5199))
        assertTrue(gate.canLoad(5200))
        assertTrue(gate.mismatch(5200))
    }
}
