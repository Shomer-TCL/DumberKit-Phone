package com.shomer.phone.helpers

import org.junit.Assert.*
import org.junit.Test

class RecordingLinkTest {
    private val key = ByteArray(32) { 10 }
    private fun tag(date: Long = 1234L, line: String? = "line1", number: String? = "+15551234567",
        component: String = "test.package/CallProvider") = RecordingLink.tag(key, date, component, line, number)

    @Test fun tagMatchesOnlyCompleteSessionIdentity() {
        val original = tag()
        assertNotNull(original)
        assertEquals(original, tag(number = "+1 (555) 123-4567"))
        assertNotEquals(original, tag(number = "+19991234567"))
        assertNotEquals(original, tag(date = 1235L))
        assertNotEquals(original, tag(line = "line2"))
        assertNotEquals(original, tag(component = "other.package/CallProvider"))
        assertNotEquals(original, RecordingLink.tag(ByteArray(32), 1234L, "test.package/CallProvider",
            "line1", "+15551234567"))
        assertNull(tag(number = "-1"))
        assertNull(tag(number = null))
        assertNull(tag(line = null))
        assertNull(tag(date = 0L))
    }

    @Test fun legacyMalformedAndPrivateNamesNeverAutoLink() {
        val oldBase = "20261130_142501_+15551234567"
        val expected = tag()
        val unique = "0123456789abcdef0123456789abcdef"
        assertEquals(expected, RecordingLink.tagFromName("${oldBase}_r1${expected}_$unique.m4a"))
        assertEquals(expected, RecordingLink.tagFromName("${oldBase}_r1${expected}_$unique (1).m4a"))
        assertNull(RecordingLink.tagFromName("$oldBase.m4a"))
        assertNull(RecordingLink.tagFromName("20261130_142501_unknown_r1${expected}_$unique.m4a"))
        assertNull(RecordingLink.tagFromName("${oldBase}_r1${expected}_short.m4a"))
    }

    @Test fun neverClaimSaveIfStopCloseBytesOrPublishFailed() {
        fun outcome(discard: Boolean = false, stop: Boolean = true, close: Boolean = true,
            bytes: Boolean = true, published: Boolean = true) =
            RecordingSaveOutcome.finish(discard, stop, close, { bytes }, { published })
        assertEquals(RecordingSaveOutcome.SAVED, outcome())
        assertEquals(RecordingSaveOutcome.DISCARDED, outcome(discard = true))
        listOf(outcome(stop = false), outcome(close = false), outcome(bytes = false), outcome(published = false))
            .forEach { assertEquals(RecordingSaveOutcome.UNVERIFIED, it) }
        assertEquals(RecordingSaveOutcome.UNVERIFIED,
            RecordingSaveOutcome.finish(false, false, true, { error("must not read") }, { error("must not publish") }))
    }
}
