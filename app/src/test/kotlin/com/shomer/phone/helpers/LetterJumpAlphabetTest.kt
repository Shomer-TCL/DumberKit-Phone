package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Test

class LetterJumpAlphabetTest {
    @Test fun retainsExistingLatinInitialAndFallback() {
        assertEquals("E", LetterJumpAlphabet.group("E", "Éli"))
        assertEquals("#", LetterJumpAlphabet.group("", "365"))
        assertEquals("#", LetterJumpAlphabet.group("Ω", "Ωμέγα"))
    }

    @Test fun recognizesHebrewInitialsAndDirectionalMarks() {
        assertEquals("ש", LetterJumpAlphabet.group("ש", "שׁלום"))
        assertEquals("א", LetterJumpAlphabet.group("\u200F", "\u200F אברהם"))
        assertEquals("מ", LetterJumpAlphabet.group("ם", "םשה"))
        assertEquals("ו", LetterJumpAlphabet.group("װ", "װייס"))
    }

    @Test fun addsOnlyPresentHebrewInitialsInAlphabetOrder() {
        val layout = LetterJumpAlphabet.cells(setOf("ש", "א", "B", "#"))
        assertEquals(('A'..'Z').map(Char::toString), layout.take(26))
        assertEquals(listOf("א", "ש", "#"), layout.drop(26))
    }
}
