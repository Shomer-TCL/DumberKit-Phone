package com.shomer.phone.vvm

/** Pure durable scheduler policy. No account identifiers, credentials, or provider data. */
internal object MailboxSyncPolicy {
    const val DEBOUNCE_MS = 3_000L
    const val MIN_EVENT_INTERVAL_MS = 30_000L
    const val STALE_MS = 5 * 60_000L
    const val MAX_RETRIES = 5
    const val MAX_DELAY_MS = 60 * 60_000L
    data class Record(val generation: Long = 0, val complete: Long = 0, val lastSync: Long = 0,
                      val unread: Int = -1, val due: Long = 0, val failures: Int = 0,
                      val attention: Boolean = false, val lastAttempt: Long = 0) {
        val pending get() = generation != complete
        val scheduled get() = pending && due > 0 && !attention
    }
    fun nextGeneration(generation: Long) = if (generation == Long.MAX_VALUE) 1L else generation + 1
    fun enqueue(old: Record, now: Long, immediate: Boolean, fresh: Boolean, foreground: Boolean = false): Record {
        if (old.attention && !immediate) return old
        if (!fresh && !immediate && old.pending) {
            // An open inbox may accelerate only normal queued work, not bypass retry backoff.
            return if (foreground && old.scheduled && old.failures == 0) old.copy(due = minOf(old.due, now.coerceAtLeast(1))) else old
        }
        if (!fresh && !immediate && old.lastSync > 0 && now >= old.lastSync && now - old.lastSync < STALE_MS) return old
        val generation = nextGeneration(old.generation)
        // A repeated carrier SMS must invalidate the old generation without defeating backoff.
        if (old.pending && old.failures > 0 && !immediate) return old.copy(generation = generation)
        val last = maxOf(old.lastSync.takeIf { it in 1..now } ?: 0L,
            old.lastAttempt.takeIf { it in 1..now } ?: 0L)
        val requested = if (immediate || foreground) now else maxOf(now + DEBOUNCE_MS,
            if (last > 0) last + MIN_EVENT_INTERVAL_MS else 0L)
        // Duplicate messages cannot indefinitely postpone a pending request.
        val due = if (old.scheduled && !immediate) minOf(old.due, requested) else requested
        return old.copy(generation = generation, due = due.coerceAtLeast(1), failures = 0, attention = false)
    }
    /** Persist a cooldown before beginning real I/O; duplicate signals during a long sync
     * cannot start a second session immediately after superseding its result. */
    fun claim(old: Record, now: Long): Record? {
        if (!old.scheduled || old.due > now) return null
        return old.copy(lastAttempt = now, due = now + MIN_EVENT_INTERVAL_MS)
    }

    fun complete(old: Record, captured: Long, unread: Int, now: Long): Record? {
        if (old.generation != captured || unread !in 0..VvmMailboxPolicy.MAX_MESSAGES) return null
        return old.copy(complete = captured, lastSync = now.coerceAtLeast(1), unread = unread,
            due = 0, failures = 0, attention = false)
    }
    fun fail(old: Record, captured: Long, now: Long, permanent: Boolean): Record {
        if (old.generation != captured) return old
        val failures = (old.failures + 1).coerceAtMost(MAX_RETRIES)
        val attention = permanent || failures >= MAX_RETRIES
        val delay = (30_000L shl (failures - 1)).coerceAtMost(MAX_DELAY_MS)
        return old.copy(failures = failures, due = if (attention) 0 else now + delay, attention = attention)
    }
    fun delay(record: Record, now: Long): Long = (record.due - now).coerceIn(0, MAX_DELAY_MS)
    fun isComplete(keys: Collection<VvmMailboxPolicy.MessageKey>, metadata: Collection<MailboxMime.Metadata>): Boolean =
        keys.size == keys.toSet().size && metadata.size == keys.size &&
            metadata.map { it.key }.toSet() == keys.toSet()
}
