package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Test

class DialpadNameKeysTest {
    @Test fun keepsLatinHebrewYiddishAndRussianSearchIndependentOfLocale() {
        assertEquals("5246", DialpadNameKeys.digits(" Jöhn "))
        assertEquals("7254", DialpadNameKeys.digits("שוּלֶם"))
        assertEquals(DialpadNameKeys.digits("וויי"), DialpadNameKeys.digits("װײ"))
        assertEquals("34", DialpadNameKeys.digits("Ёй"))
    }
}
