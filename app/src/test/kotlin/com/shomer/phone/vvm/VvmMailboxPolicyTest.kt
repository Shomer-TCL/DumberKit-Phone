package com.shomer.phone.vvm

import org.junit.Assert.*
import org.junit.Test

class VvmMailboxPolicyTest {
    private val syntheticStatus = mapOf("st" to "R", "rc" to "0", "srv" to "mail.imsvm.com",
        "ipt" to "143", "u" to "fixture", "pw" to "fixture-secret")

    @Test fun statusOnlyExistingCarrierMailbox() {
        assertNotNull(VvmMailboxPolicy.status(syntheticStatus))
        for (bad in listOf("N", "P", "B", "U")) assertNull(VvmMailboxPolicy.status(syntheticStatus + ("st" to bad)))
        assertNull(VvmMailboxPolicy.status(syntheticStatus + ("rc" to "2")))
        assertNull(VvmMailboxPolicy.status(syntheticStatus + ("ipt" to "80")))
        assertNull(VvmMailboxPolicy.status(syntheticStatus + ("pw" to "bad\r\nLOGIN")))
        assertFalse(VvmMailboxPolicy.status(syntheticStatus).toString().contains("fixture-secret"))
    }

    @Test fun noArbitraryHostnameOrSuffixConfusion() {
        for (bad in listOf("imsvm.com.evil.test", "fakeimsvm.com", "127.0.0.1", "https://mail.imsvm.com", "mail.imsvm.com.", "mail.imsvm.com@evil.test"))
            assertNull(VvmMailboxPolicy.approvedHost(bad))
        assertEquals("mail.imsvm.com", VvmMailboxPolicy.approvedHost("MAIL.IM SVM.COM".replace(" ", "")))
    }

    @Test fun mailboxUsernameMustMatchEntireSelectedSimNumber() {
        assertTrue(VvmMailboxPolicy.subscriberMatches("15551234567@fixture.test", listOf("+1 (555) 123-4567")))
        assertFalse(VvmMailboxPolicy.subscriberMatches("15551234567@fixture.test", listOf("5559994567")))
        assertFalse(VvmMailboxPolicy.subscriberMatches("15551234567@fixture.test", emptyList()))
        assertFalse(VvmMailboxPolicy.subscriberMatches("15551234567@fixture.test", listOf("5551234567", "5555555555")))
        assertFalse(VvmMailboxPolicy.subscriberMatches("unrecognized@fixture.test", listOf("5551234567")))
    }

    @Test fun lineRejectionReasonsDoNotExposeIdentity() {
        val user = "15551234567@fixture.test"
        assertEquals(VvmMailboxPolicy.LineMatch.MATCH, VvmMailboxPolicy.lineMatch(user, listOf("+1 (555) 123-4567")))
        assertEquals(VvmMailboxPolicy.LineMatch.UNAVAILABLE, VvmMailboxPolicy.lineMatch(user, listOf("unknown")))
        assertEquals(VvmMailboxPolicy.LineMatch.CONFLICT, VvmMailboxPolicy.lineMatch(user, listOf("5551234567", "5555555555")))
        assertEquals(VvmMailboxPolicy.LineMatch.MISMATCH, VvmMailboxPolicy.lineMatch(user, listOf("5559994567")))
    }

    @Test fun statusWindowAndMessageGenerationAreExact() {
        assertTrue(VvmMailboxPolicy.eligible("a", "a", 120001, 1))
        assertFalse(VvmMailboxPolicy.eligible("a", "b", 100, 1))
        assertFalse(VvmMailboxPolicy.eligible("a", "a", 120002, 1))
        assertFalse(VvmMailboxPolicy.eligible("a", "a", 0, 1))
        assertEquals(VvmMailboxPolicy.MessageKey(1, 2), VvmMailboxPolicy.MessageKey.parse("shomer-vvm3:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa:1:2"))
        assertNull(VvmMailboxPolicy.MessageKey.parse("shomer-vvm3:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa:1:0"))
        assertNull(VvmMailboxPolicy.MessageKey.parse("shomer-vvm3:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa:1:4294967296"))
    }
}
