package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CallBackIdentityTest {
    @Test fun earlyDeliveryCannotPostEvenOneMillisecondBeforeDue() {
        assertFalse(CallBackIdentity.isDue(1000, 999))
        assertTrue(CallBackIdentity.isDue(1000, 1000))
        assertTrue(CallBackIdentity.isDue(1000, 1001))
    }

    @Test fun differentHighBitsAndActionsAreRetained() {
        val low = 41L
        val high = (1L shl 32) + low
        assertEquals(low.toInt(), high.toInt())
        assertNotEquals(CallBackIdentity.path("due", low), CallBackIdentity.path("due", high))
        assertNotEquals(CallBackIdentity.path("call", high), CallBackIdentity.path("done", high))
    }
}
