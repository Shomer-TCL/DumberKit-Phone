package com.shomer.phone.helpers

import com.shomer.phone.helpers.OutgoingDialPolicy.Action
import com.shomer.phone.helpers.OutgoingDialPolicy.Mode
import org.junit.Assert.*
import org.junit.Test

class OutgoingDialPolicyTest {
    @Test fun parsesInternationalFormattingAndKeepsPostDialSeparate() {
        val target = requireNotNull(OutgoingDialPolicy.parse("+۱ (202) 555-0103,11;4#"))
        assertEquals("+12025550103", target.network)
        assertEquals(",11;4#", target.postDial)
        assertEquals(target.network + target.postDial, target.dial)
    }

    @Test fun malformedOrUnboundedInputCannotBecomeAnOutgoingDestination() {
        listOf(null, "", "  ", ";;", "+", "1+2", "1;+2", "-1", "-3", "12\n34", "12#invalid", "1".repeat(129))
            .forEach { assertNull(OutgoingDialPolicy.parse(it)) }
    }

    @Test fun externallySuppliedDigitsCannotBecomeALocalCode() {
        val edit = OutgoingDialPolicy.LocalComposition()
        assertFalse(edit.replace("", false))
        assertFalse(edit.replace("10", true))
        assertFalse(edit.replace("101", true))
        assertFalse(edit.replace("1011", false))
        assertTrue(edit.replace("", true))
        assertTrue(edit.replace("1", true))
        edit.reset()
        assertFalse(edit.replace("11", true))
    }

    @Test fun exactDisappearingLineIsNotReplacedEvenIfOneOtherLineRemains() {
        val action = OutgoingDialPolicy.resolve(listOf("other"), Mode.EXACT, "requested",
            null, null, "other", false)
        assertEquals(Action.STALE, action.action)
        assertNull(action.selected)
    }

    @Test fun noLineDenotesNoCallAndStalePreferencesRequireAnExplicitChoice() {
        assertEquals(Action.NONE, OutgoingDialPolicy.resolve<String>(emptyList(), Mode.AUTOMATIC, null,
            null, null, null, false).action)
        assertEquals(Action.SELECT, OutgoingDialPolicy.resolve(listOf("available"), Mode.AUTOMATIC, null,
            "gone", null, "available", false).action)
        assertEquals(Action.SELECT, OutgoingDialPolicy.resolve(listOf("available"), Mode.AUTOMATIC, null,
            null, "gone", "available", false).action)
        assertEquals(Action.SELECT, OutgoingDialPolicy.resolve(listOf("available"), Mode.CHOOSE, null,
            null, null, "available", false).action)
    }

    @Test fun validPreferencesAndSingleEnabledAccountAreDeterministic() {
        val result = OutgoingDialPolicy.resolve(listOf("second", "first"), Mode.AUTOMATIC, null,
            "first", "second", "second", true)
        assertEquals(Action.USE, result.action)
        assertEquals("first", result.selected)
        assertEquals("available", OutgoingDialPolicy.resolve(listOf("available"), Mode.AUTOMATIC, null,
            null, null, null, true).selected)
    }

    @Test fun queuedUITransferCanOnlyBeClaimedOnceBySameDestinationAndBeforeExpiry() {
        var clock = 50L
        var serial = 0
        val vault = OutgoingRequestVault<String>({ clock }, { "token-${++serial}" })
        val token = vault.offer("5550101", "original")
        assertEquals("original", vault.claim(token, "5550101"))
        assertNull(vault.claim(token, "5550101"))
        val wrongNumber = vault.offer("5550101", "hold")
        assertNull(vault.claim(wrongNumber, "5550102"))
        assertNull(vault.claim(wrongNumber, "5550101"))
        val expired = vault.offer("5550101", "late")
        clock += 5_001L
        assertNull(vault.claim(expired, "5550101"))
        val gone = vault.offer("5550101", "canceled")
        vault.cancel(gone)
        assertNull(vault.claim(gone, "5550101"))
    }
}
