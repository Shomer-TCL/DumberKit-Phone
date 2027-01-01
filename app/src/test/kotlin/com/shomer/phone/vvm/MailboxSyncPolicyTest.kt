package com.shomer.phone.vvm

import org.junit.Assert.*
import org.junit.Test
import java.io.Closeable

class MailboxSyncPolicyTest {
    private val p = MailboxSyncPolicy
    private val now = 1_000_000L

    @Test fun duplicateSignalsCoalesceAndSupersedeOldSnapshot() {
        val first = p.enqueue(MailboxSyncPolicy.Record(), now, immediate = false, fresh = true)
        val second = p.enqueue(first, now + 1000, immediate = false, fresh = true)
        assertEquals(now + p.DEBOUNCE_MS, first.due)
        assertEquals(first.due, second.due)
        assertNotEquals(first.generation, second.generation)
        assertNull(p.complete(second, first.generation, 0, now + 5000))
        val complete = p.complete(second, second.generation, 2, now + 5000)!!
        assertEquals(2, complete.unread)
        assertFalse(complete.pending)
        assertEquals(0L, complete.due)
        val event = p.enqueue(complete, now + 5500, false, true)
        assertEquals(complete.lastSync + p.MIN_EVENT_INTERVAL_MS, event.due)
    }

    @Test fun inFlightClaimPersistsCooldownForNewCarrierSignal() {
        val requested = p.enqueue(MailboxSyncPolicy.Record(), now, false, true)
        assertNull(p.claim(requested, now))
        val started = p.claim(requested, requested.due)!!
        assertEquals(requested.due, started.lastAttempt)
        val signal = p.enqueue(started, requested.due + 1000, false, true)
        assertEquals(started.lastAttempt + p.MIN_EVENT_INTERVAL_MS, signal.due)
        assertNull(p.complete(signal, started.generation, 0, now + 5000))
        assertNull(p.claim(signal, now + 5000))
    }

    @Test fun offlineFailurePreservesUnreadAndBackoffAgainstDuplicateSms() {
        val first = p.enqueue(MailboxSyncPolicy.Record(), now, true, true)
        val ready = p.complete(first, first.generation, 3, now)!!
        val pending = p.enqueue(ready, now + 100, false, true)
        val failed = p.fail(pending, pending.generation, now + 1000, false)
        assertEquals(3, failed.unread)
        assertEquals(now, failed.lastSync)
        assertTrue(failed.pending)
        val again = p.enqueue(failed, now + 1100, false, true)
        assertEquals(failed.due, again.due)
        assertEquals(failed.failures, again.failures)
        assertNotEquals(failed.generation, again.generation)
        assertNull(p.complete(again, failed.generation, 0, now + 2000))
        val force = p.enqueue(again, now + 1200, true, true)
        assertEquals(now + 1200, force.due)
        assertEquals(0, force.failures)
    }

    @Test fun transientAttemptsBoundedAndPermanentRequiresExplicitRetry() {
        var record = p.enqueue(MailboxSyncPolicy.Record(), now, true, true)
        repeat(p.MAX_RETRIES) { record = p.fail(record, record.generation, now, false) }
        assertTrue(record.attention)
        assertFalse(record.scheduled)
        val blocked = p.fail(p.enqueue(MailboxSyncPolicy.Record(), now, true, true), 1, now, true)
        assertTrue(blocked.attention)
        assertEquals(blocked, p.enqueue(blocked, now + 5000, false, true))
        assertFalse(p.enqueue(blocked, now + 5000, true, true).attention)
        assertEquals(blocked, p.fail(blocked, blocked.generation + 1, now, false))
    }

    @Test fun staleForegroundOpenOnlyAcceleratesNormalWorkNotBackoff() {
        val initial = p.enqueue(MailboxSyncPolicy.Record(), now, false, false)
        val foreground = p.enqueue(initial, now + 1000, false, false, foreground = true)
        assertEquals(initial.generation, foreground.generation)
        assertEquals(now + 1000, foreground.due)
        val done = p.complete(initial, initial.generation, 0, now + 3000)!!
        assertEquals(done, p.enqueue(done, now + 4000, false, false, foreground = true))
        assertTrue(p.enqueue(done, now + 3000 + p.STALE_MS, false, false, foreground = true).pending)
        val failure = p.fail(initial, initial.generation, now + 3000, false)
        assertEquals(failure, p.enqueue(failure, now + 4000, false, false, foreground = true))
    }

    @Test fun partialDuplicateAndChangedUidValidityNeverAuthoritative() {
        val one = VvmMailboxPolicy.MessageKey(42, 12)
        val two = VvmMailboxPolicy.MessageKey(42, 13)
        val changed = VvmMailboxPolicy.MessageKey(43, 12)
        fun metadata(key: VvmMailboxPolicy.MessageKey, seen: Boolean) =
            MailboxMime.Metadata(key, seen, "", 1L, 1)
        assertTrue(p.isComplete(emptyList(), emptyList()))
        assertTrue(p.isComplete(listOf(one, two), listOf(metadata(two, true), metadata(one, false))))
        assertFalse(p.isComplete(listOf(one, two), listOf(metadata(one, false))))
        assertFalse(p.isComplete(listOf(one, two), listOf(metadata(one, false), metadata(one, false))))
        assertFalse(p.isComplete(listOf(one), listOf(metadata(changed, false))))
        assertFalse(p.isComplete(listOf(one, one), listOf(metadata(one, false), metadata(one, true))))
        assertNull(p.complete(p.enqueue(MailboxSyncPolicy.Record(), now, true, true), 1, -1, now))
    }

    @Test fun revokeCancelsCurrentAndLaterSocketAndDetachIsIdentityScoped() {
        val cancellation = MailboxCancel()
        var closed = 0
        val one = Closeable { closed++ }
        val two = Closeable { closed += 10 }
        cancellation.attach(one)
        cancellation.detach(two)
        cancellation.cancel()
        assertEquals(1, closed)
        assertFalse(cancellation.active())
        cancellation.attach(two)
        assertEquals(11, closed)
        cancellation.cancel()
        assertEquals(11, closed)
        val other = MailboxCancel()
        other.attach(one)
        other.detach(one)
        other.cancel()
        assertEquals(11, closed)
    }
}
