package com.shomer.phone.helpers

import com.shomer.phone.models.HistoryIdentity
import org.junit.Assert.*
import org.junit.Test

class CallHistoryPolicyTest {
    @Test fun privatePresentationAndProviderSentinelsNeverBecomePublicNumbers() {
        assertEquals("+12025550100", CallHistoryPolicy.visibleNumber("+12025550100", 1))
        listOf(0, 2, 3, 4, 5).forEach {
            assertNull(CallHistoryPolicy.visibleNumber("+12025550100", it))
        }
        listOf(null, "", " ", "-1", "-2", "-3").forEach {
            assertNull(CallHistoryPolicy.visibleNumber(it, 1))
        }
    }

    @Test fun archivedProviderIdCannotBecomeIdentityForLiveMutation() {
        val old = HistoryIdentity.Archived(7, 55, "test/component", "sim", 1)
        val live = HistoryIdentity.Live(55, 20, "+12025550100", "test/component", "sim", 1, 3)
        assertNull(CallHistoryPolicy.liveIdentity(old))
        assertEquals(live, CallHistoryPolicy.liveIdentity(live))
        val (selection, args) = CallHistoryPolicy.exactSelector(listOf("_id" to "55", "date" to "20",
            "account" to null, "presentation" to "1", "number" to "+12025550100"))
        assertEquals("_id = ? AND date = ? AND account IS NULL AND presentation = ? AND number = ?", selection)
        assertArrayEquals(arrayOf("55", "20", "1", "+12025550100"), args)
    }

    @Test fun outgoingRepresentativeCannotHideGenuineMissInSameGroup() {
        data class Row(val id: Int, val type: Int, val grouped: List<Row>? = null)
        val outgoing = Row(10, 2)
        val missed = Row(11, 3)
        val displayed = outgoing.copy(grouped = listOf(outgoing, missed))
        assertEquals(listOf(missed), CallHistoryPolicy.leafMatches(listOf(displayed), { it.grouped }) { it.type == 3 })
    }

    @Test fun warmHistoryLabelsRequireCurrentProjectionAndFreshPrivateProof() {
        val shared = listOf("private-row-a")
        assertTrue(CallHistoryPolicy.canUseHistoryLabels(true, shared, "ready", shared, "ready"))
        assertTrue(CallHistoryPolicy.canUseHistoryLabels(true, emptyList<String>(), "absent", emptyList(), "absent"))
        assertFalse(CallHistoryPolicy.canUseHistoryLabels(false, shared, "ready", shared, "ready"))
        assertFalse(CallHistoryPolicy.canUseHistoryLabels(true, shared, "ready", emptyList(), "ready")) // opt-out
        assertFalse(CallHistoryPolicy.canUseHistoryLabels(true, shared, "ready", listOf("replacement"), "ready"))
        assertFalse(CallHistoryPolicy.canUseHistoryLabels(true, emptyList<String>(), "absent", emptyList(), "denied"))
        assertFalse(CallHistoryPolicy.canUseHistoryLabels(true, emptyList<String>(), "ready", emptyList(), "error"))
    }

    @Test fun continuationRechecksOldRowsAndRetractsAllStaleLabels() {
        data class Row(val id: Int, val number: String, val label: String)
        val old = listOf(Row(5, "private", "Previously shared name"), Row(4, "allowed", "Old label"))
        val next = listOf(Row(3, "blocked", "Cached name"), Row(2, "new", "Another cached name"))
        val hiddenNow = setOf("private", "blocked")
        val visible = CallHistoryPolicy.privacyPage(old, next, { it.number !in hiddenNow }) { it.copy(label = it.number) }
        assertEquals(listOf(Row(4, "allowed", "allowed"), Row(2, "new", "new")), visible)
    }

    @Test fun exactKeysNeverConfuseSharedSuffixesAndSearchDoesNotConflateDialCommands() {
        fun key(s: String) = CallHistoryPolicy.exactNumber(s) { null }
        assertNotEquals(key("+44 2025550100"), key("+1 2025550100"))
        assertNotEquals(key("2025550100,5"), key("2025550100;5"))
        assertEquals(key("202 555-0100"), key("(202) 555-0100"))
        assertEquals("12025550100", CallHistoryPolicy.digitsForSearch("+١ 202 (555) 0100"))
        assertNull(CallHistoryPolicy.digitsForSearch("#11"))
    }
    @Test fun twentyThousandCallExactNumberScanNormalizesOnlyDistinctSpellings() {
        var normalizations = 0
        fun exact(value: String) = CallHistoryPolicy.exactNumber(value) { null }
        val target = exact("+1 202 555 0199")!!
        val matcher = ExactHistoryNumberMatcher(target) { value ->
            normalizations++
            exact(value)
        }
        val values = listOf("+12025550199", "+1 (202) 555-0199", "+44 2025550199", "2025550199;1", null, " ")
        val start = System.nanoTime()
        val matched = (0 until 20_000).map { values[it % values.size] }.count(matcher::matches)
        val elapsed = System.nanoTime() - start
        assertEquals((0 until 20_000).count { it % values.size in 0..1 }, matched)
        assertEquals(5, normalizations)
        println("Synthetic 20000-call scan: $elapsed ns, distinct normalizations=$normalizations, exact matches=$matched")
    }
}
