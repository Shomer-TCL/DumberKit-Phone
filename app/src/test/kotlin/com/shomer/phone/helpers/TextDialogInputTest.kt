package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextDialogInputTest {
    @Test fun blankRequiredInputIsNotASubmission() {
        assertNull(textDialogSubmitValue("", allowEmpty = false))
        assertNull(textDialogSubmitValue("  \t\n ", allowEmpty = false))
    }

    @Test fun anEmptyOptionalNoteCanBeSavedOrCleared() {
        assertEquals("", textDialogSubmitValue("", allowEmpty = true))
        assertEquals("", textDialogSubmitValue("  \n ", allowEmpty = true))
    }

    @Test fun nonBlankInputKeepsExistingTrimmingAndInteriorCharacters() {
        assertEquals("Text\nmessage", textDialogSubmitValue(" Text\nmessage ", allowEmpty = false))
        assertEquals("+1 (202) 555-0101", textDialogSubmitValue(" +1 (202) 555-0101 ", allowEmpty = false))
    }
}
