package com.shomer.phone.helpers

import com.shomer.phone.helpers.SpeedDialCode.Hold
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeedDialCodeTest {
    private val saved = setOf(2, 22, 47, 99)
    private fun hold(typed: String) = SpeedDialCode.onHold(typed) { it in saved }

    @Test fun holdingOneAloneIsTheVoicemail() {
        assertEquals(Hold.Voicemail, hold("1"))
    }

    @Test fun holdingADigitInAnEmptyDialPadUsesThatSlot() {
        assertEquals(Hold.Dial(2), hold("2"))
        assertEquals(Hold.OfferToSet(3), hold("3"))
        assertEquals(Hold.OfferToSet(9), hold("9"))
    }

    @Test fun oneTypedDigitThenAHeldDigitIsTheTwoDigitSlot() {
        assertEquals(Hold.Dial(22), hold("22"))
        assertEquals(Hold.Dial(47), hold("47"))
        assertEquals(Hold.Dial(99), hold("99"))
        assertEquals(Hold.OfferToSet(11), hold("11"))
        assertEquals(Hold.OfferToSet(10), hold("10"))
        assertEquals(Hold.OfferToSet(23), hold("23"))
    }

    @Test fun longerNumbersLeadingZeroAndSymbolsAreNoShortcut() {
        assertEquals(Hold.None, hold("0"))
        assertEquals(Hold.None, hold("02"))
        assertEquals(Hold.None, hold("222"))
        assertEquals(Hold.None, hold("2*"))
        assertEquals(Hold.None, hold(""))
        assertNull(SpeedDialCode.slotOf("1"))
        assertNull(SpeedDialCode.slotOf("100"))
        assertEquals(2, SpeedDialCode.slotOf("2"))
        assertEquals(99, SpeedDialCode.slotOf("99"))
    }

    @Test fun typingASlotNumberOnTheListJumpsToIt() {
        val jump = SpeedDialSlotJump(windowMs = 1500)
        assertEquals(4, jump.digit(4, 1000))
        assertEquals(47, jump.digit(7, 1500))
        assertNull(jump.digit(1, 5000))
        assertEquals(15, jump.digit(5, 5100))
        assertEquals(2, jump.digit(2, 9000))
        assertEquals(3, jump.digit(3, 20000))
        assertNull(jump.digit(0, 30000))
        assertEquals(9, jump.digit(9, 30100))
    }
}
