package com.shomer.phone.helpers

import org.junit.Assert.*
import org.junit.Test

class PhoneReviewSafetyTest {
    @Test fun restoreConsumesOccurrencesOneForOne() {
        val firstRestore = RestoreOccurrences(listOf("same"))
        assertTrue(firstRestore.consume("same"))
        assertFalse(firstRestore.consume("same"))
        assertFalse(firstRestore.consume("different"))
        val retry = RestoreOccurrences(listOf("same", "same"))
        assertTrue(retry.consume("same"))
        assertTrue(retry.consume("same"))
        assertFalse(retry.consume("same"))
    }

    @Test fun privateSentinelsAndServiceCodesCannotBecomeCallbackNumbers() {
        listOf(null, "", "-1", "  -2 ", "-3", "tel:+15550001234", "*67", "123;456", "123+456").forEach {
            assertNull(it, missedDestination(it))
        }
        assertEquals("+15550001234", missedDestination("+1 (555) 000-1234"))
        assertEquals("5550001234", missedDestination("555-000-1234"))
    }

    @Test fun aggregateMissesRequireAConsistentOrAnchoredSnapshot() {
        assertTrue(canAcknowledgeMissedSnapshot(3, 3, false, false))
        assertTrue(canAcknowledgeMissedSnapshot(3, 1, true, true))
        assertFalse(canAcknowledgeMissedSnapshot(3, 1, false, false))
        assertFalse(canAcknowledgeMissedSnapshot(3, 3, true, false))
        assertFalse(canAcknowledgeMissedSnapshot(3, 4, true, true))
        assertFalse(canAcknowledgeMissedSnapshot(1, 0, false, false))
    }

    @Test fun vcardFullMatchCanRepeatButDoesNotCombineTwoContacts() {
        val a = VcfIdentity.Fields("Name", setOf("111"), setOf("a@example.test"))
        val b = VcfIdentity.Fields("Name", setOf("222"), setOf("b@example.test"))
        val incoming = VcfIdentity.Fields("Name", setOf("111"), setOf("b@example.test"))
        assertTrue(a.overlaps(incoming))
        assertTrue(b.overlaps(incoming))
        assertFalse(a.covers(incoming))
        assertFalse(b.covers(incoming))
        assertTrue(a.covers(a))
        assertFalse(a.overlaps(VcfIdentity.Fields("Name", setOf("+111"), setOf("c@example.test"))))
    }

    @Test fun invalidatedStartCannotRetargetToAnEqualOrNewCall() {
        var next = 0
        val gate = RecordingStartGate<Any> { (++next).toString() }
        val ended = Any()
        val live = Any()
        val old = gate.issue(ended, "same")
        assertNull(gate.issue(live, "same"))
        gate.invalidateIf { it === ended }
        val fresh = gate.issue(live, "same")
        assertNull(gate.take(old) { true })
        assertTrue(gate.hasPending())
        assertSame(live, gate.take(fresh) { it === live }?.first)
        assertNull(gate.take(fresh) { true })
        assertNull(gate.take(gate.issue(live, "same")) { false })
        assertFalse(gate.hasPending())
    }

    @Test fun sameFilenameOrLengthDoesNotProveRecordingContent() {
        fun fingerprint(text: String) = text.byteInputStream().use(RecordingSafety::fingerprint)
        assertEquals(fingerprint("test recording"), fingerprint("test recording"))
        assertNotEquals(fingerprint("test recording"), fingerprint("fake recording"))
        assertNotEquals(fingerprint("test recording"), fingerprint("test record"))
        assertEquals(0L, fingerprint("").bytes)
    }
}
