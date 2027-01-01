package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LegacyVvmPolicyTest {
    @Test fun exactStockCarrierFallbackOnly() {
        for (sim in listOf("310004", "310010", "310012", "310013", "310890", "310910", "311110", "311390",
            "311480", "311481", "311489") + (311270..311289).map(Int::toString)) {
            assertEquals("//VZWVVM", LegacyVvmPolicy.prefix(null, false, "//VVM", sim))
        }
        for (sim in listOf("310260", "310590", "302220", "311490", "", null)) {
            assertNull(LegacyVvmPolicy.prefix(null, false, "//VVM", sim))
        }
    }

    @Test fun configuredProtocolTakesPrecedenceAndOnlyLegacy() {
        assertEquals("//VZWVVM", LegacyVvmPolicy.prefix("vvm_type_vvm3", true, "//VVM", "310260"))
        assertEquals("//VVM", LegacyVvmPolicy.prefix("vvm_type_omtp", true, "//VVM", "310260"))
        assertNull(LegacyVvmPolicy.prefix("vvm_type_vvm3", false, "//VZWVVM", "311480"))
        assertNull(LegacyVvmPolicy.prefix("unrecognized", true, "//VVM", "311480"))
        assertNull(LegacyVvmPolicy.prefix("vvm_type_omtp", true, "//", "311480"))
    }

    @Test fun exactMessageGrammarAndMalformedNeverClears() {
        assertEquals(3, LegacyVvmPolicy.count("SYNC", "NM", "3", null))
        assertEquals(0, LegacyVvmPolicy.count("SYNC", "MBU", "0", null))
        assertEquals(4, LegacyVvmPolicy.count("MBOXUPDATE", null, null, "4"))
        assertEquals(0, LegacyVvmPolicy.count("MBOXUPDATE", null, null, "0"))
        assertEquals(-1, LegacyVvmPolicy.count("SYNC", "NM", "255", null))
        for (bad in listOf(null, "", "-1", "+2", "1a", " 2", "2147483648")) {
            assertNull(LegacyVvmPolicy.count("SYNC", "MBU", bad, null))
            assertNull(LegacyVvmPolicy.count("MBOXUPDATE", null, null, bad))
        }
        assertNull(LegacyVvmPolicy.count("STATUS", "NM", "3", "4"))
        assertNull(LegacyVvmPolicy.count("SYNC", "GU", "3", "4"))
    }

    @Test fun independentStateDoesNotDiscardActiveOtherSource() {
        assertEquals(2, LegacyVvmPolicy.merge(0, 2))
        assertEquals(3, LegacyVvmPolicy.merge(3, 0))
        assertEquals(3, LegacyVvmPolicy.merge(3, 2))
        assertEquals(0, LegacyVvmPolicy.merge(0, 0))
        assertEquals(-1, LegacyVvmPolicy.merge(-1, 0))
        assertEquals(2, LegacyVvmPolicy.merge(-1, 2))
    }
    @Test fun diagnosticCategoriesNeverExposeCarrierFieldsOrChangeInterpretation() {
        assertEquals(LegacyVvmPolicy.Grammar.SYNC_MBU, LegacyVvmPolicy.grammar("SYNC", "MBU"))
        assertEquals(LegacyVvmPolicy.Grammar.STATUS, LegacyVvmPolicy.grammar("STATUS", "private"))
        assertEquals(LegacyVvmPolicy.Grammar.OTHER, LegacyVvmPolicy.grammar("private", "private"))
        assertEquals(LegacyVvmPolicy.CountShape.NOT_APPLICABLE, LegacyVvmPolicy.countShape(LegacyVvmPolicy.Grammar.STATUS, "0", "0"))
        assertEquals(LegacyVvmPolicy.CountShape.MISSING, LegacyVvmPolicy.countShape(LegacyVvmPolicy.Grammar.SYNC_MBU, null, "0"))
        assertEquals(LegacyVvmPolicy.CountShape.INVALID, LegacyVvmPolicy.countShape(LegacyVvmPolicy.Grammar.SYNC_MBU, "", "0"))
        assertEquals(LegacyVvmPolicy.CountShape.VALID, LegacyVvmPolicy.countShape(LegacyVvmPolicy.Grammar.SYNC_MBU, "0", null))
        assertEquals(LegacyVvmPolicy.CountShape.VALID, LegacyVvmPolicy.countShape(LegacyVvmPolicy.Grammar.MBOXUPDATE, null, "0"))
        assertNull(LegacyVvmPolicy.count("SYNC", "MBU", null, "0"))
        assertNull(LegacyVvmPolicy.count("STATUS", "MBU", "0", "0"))
    }
    @Test fun missingMbuCompatibilityRequiresExactProfileAbsentFieldAndOnePriorMessage() {
        assertEquals(true, LegacyVvmPolicy.exactVvm3(null, "//VZWVVM", "311480"))
        assertEquals(true, LegacyVvmPolicy.exactVvm3("vvm_type_vvm3", "//VZWVVM", "310260"))
        assertEquals(false, LegacyVvmPolicy.exactVvm3("vvm_type_omtp", "//VZWVVM", "311480"))
        assertEquals(false, LegacyVvmPolicy.exactVvm3(null, "//VZWVVM", "310260"))
        assertEquals(false, LegacyVvmPolicy.exactVvm3("vvm_type_vvm3", "//VVM", "311480"))
        assertEquals(true, LegacyVvmPolicy.missingMbuClear(true, "SYNC", "MBU", false, 1))
        for (count in listOf(-1, 0, 2, 3, 254))
            assertEquals(false, LegacyVvmPolicy.missingMbuClear(true, "SYNC", "MBU", false, count))
        assertEquals(false, LegacyVvmPolicy.missingMbuClear(false, "SYNC", "MBU", false, 1))
        assertEquals(false, LegacyVvmPolicy.missingMbuClear(true, "SYNC", "MBU", true, 1))
        assertEquals(false, LegacyVvmPolicy.missingMbuClear(true, "SYNC", "NM", false, 1))
        assertEquals(false, LegacyVvmPolicy.missingMbuClear(true, "STATUS", "MBU", false, 1))
        assertEquals(false, LegacyVvmPolicy.missingMbuClear(true, "MBOXUPDATE", null, false, 1))
    }
    @Test fun restoreRequiresGenuinePositiveNmAndMissingUndismissedNotice() {
        assertEquals(true, LegacyVvmPolicy.restoreUnchanged("SYNC", "NM", 1, 1, true))
        assertEquals(true, LegacyVvmPolicy.restoreUnchanged("SYNC", "NM", -1, -1, true))
        assertEquals(false, LegacyVvmPolicy.restoreUnchanged("SYNC", "NM", 1, 1, false))
        assertEquals(false, LegacyVvmPolicy.restoreUnchanged("SYNC", "NM", 0, 0, true))
        assertEquals(false, LegacyVvmPolicy.restoreUnchanged("SYNC", "MBU", 1, 1, true))
        assertEquals(false, LegacyVvmPolicy.restoreUnchanged("MBOXUPDATE", null, 1, 1, true))
        assertEquals(false, LegacyVvmPolicy.restoreUnchanged("STATUS", "NM", 1, 1, true))
    }
}
