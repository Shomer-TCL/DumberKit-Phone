package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContactNumberChoicePolicyTest {
    @Test fun providerFallbackProducesExactDisplayAndActionNumber() {
        assertEquals("+12025550101", ContactNumberChoicePolicy.resolve("Desk extension", "+1 (202) 555-0101"))
        assertEquals("2025550102", ContactNumberChoicePolicy.resolve("202-555-0102", "+12025550103"))
        assertNull(ContactNumberChoicePolicy.resolve("Desk extension", "Not a number"))
    }

    @Test fun existingSmsRestrictionsAndDialSuffixesRemainDistinct() {
        assertEquals("2025550101,12", ContactNumberChoicePolicy.resolve("202-555-0101,12", null))
        assertNull(ContactNumberChoicePolicy.resolve("202-555-0101,12", "+12025550101", smsOnly = true))
        assertNull(ContactNumberChoicePolicy.resolve(null, "*123#", smsOnly = true))
        assertEquals("2025550101", ContactNumberChoicePolicy.resolve(null, "202-555-0101", smsOnly = true))
    }
}
