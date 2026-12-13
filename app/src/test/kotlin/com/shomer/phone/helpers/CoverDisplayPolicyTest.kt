package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoverDisplayPolicyTest {
    private data class Candidate(val logicalId: Int, val label: String, val verifiedHardware: Boolean = false)

    @Test
    fun unknownFirmwareNeverUsesAnOtherwisePlausibleDisplay() {
        val candidates = listOf(Candidate(1, "Built-in Screen"), Candidate(2, "AARE car"))
        assertNull(CoverDisplayPolicy.select(candidates, verifiedPhysicalCover = null))
        assertNull(CoverDisplayPolicy.select(candidates.take(1), verifiedPhysicalCover = null))
    }

    @Test
    fun virtualDisplayDoesNotBecomeTheCoverWhenItReusesTheSameIdOrName() {
        val actual = Candidate(7, "Cover", verifiedHardware = true)
        val unrelated = Candidate(7, "Cover")
        assertEquals(actual, CoverDisplayPolicy.select(listOf(unrelated, actual)) { it.verifiedHardware })
        assertNull(CoverDisplayPolicy.select(listOf(unrelated)) { it.verifiedHardware })
    }

    @Test
    fun ambiguousIdentityDoesNotDisplayCallerDetails() {
        assertNull(CoverDisplayPolicy.select(listOf(Candidate(7, "Cover", true), Candidate(8, "Cover", true))) {
            it.verifiedHardware
        })
    }
}
