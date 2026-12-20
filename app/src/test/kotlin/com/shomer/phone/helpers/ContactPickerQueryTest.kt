package com.shomer.phone.helpers

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactPickerQueryTest {
    private fun matches(text: String, vararg numbers: String) =
        ContactPickerQuery(text).matches("River  Synthetic", "Moon", numbers.asSequence())

    @Test fun matchesVisibleNameAndNicknameIgnoringCaseAndExtraSpacing() {
        assertTrue(matches("  rivER   synthetic "))
        assertTrue(matches("mOOn"))
        assertTrue(ContactPickerQuery("synthetic river").matches("Synthetic River", "Riv", emptySequence()))
        assertTrue(matches("  "))
        assertFalse(matches("another contact"))
    }

    @Test fun matchesFormattedAndUnicodeDigitsInAnyStoredNumber() {
        assertTrue(matches("(202)  555", "404-555-0134", "+1 202-555-0142"))
        assertTrue(matches("٠١٤٢", "+1 202-555-0142"))
        assertFalse(matches("0199", "+1 202-555-0142"))
    }

    @Test fun networkSearchDoesNotInterpretAServiceCodeOrAStoredExtensionAsAPhoneNumber() {
        assertFalse(matches("9876", "202-555-0142,9876"))
        assertFalse(matches("0142,9876", "202-555-0142,9876"))
        assertFalse(matches("123", "*123#"))
        assertTrue(matches("0142", "202-555-0142,9876"))
    }
}
