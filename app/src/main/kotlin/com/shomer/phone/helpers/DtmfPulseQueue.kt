package com.shomer.phone.helpers

/** Runs on the Telecom callback thread. Every stop is bound to the call that started the tone. */
internal class DtmfPulseQueue<T : Any>(
    private val toneMs: Long,
    private val gapMs: Long,
    private val schedule: (Long, () -> Unit) -> (() -> Unit),
    private val isEligible: (T) -> Boolean,
    private val startTone: (T, Char) -> Boolean,
    private val stopTone: (T) -> Unit,
    private val maxPending: Int = 24,
) {
    private val pending = ArrayDeque<Char>()
    private var owner: T? = null
    private var sounding = false
    private var cancelTimer: (() -> Unit)? = null
    private var generation = 0L

    fun enqueue(target: T, digit: Char): Boolean {
        if (digit !in "0123456789*#" || !isEligible(target)) return false
        if (owner !== target) cancel()
        if (pending.size >= maxPending) return false
        owner = target
        pending.addLast(digit)
        return if (!sounding && cancelTimer == null) startNext(target) else true
    }

    fun retainOnly(target: T?) {
        val current = owner ?: return
        if (current !== target || !isEligible(current)) cancel()
    }

    fun cancel() {
        generation++
        cancelTimer?.invoke()
        cancelTimer = null
        pending.clear()
        val current = owner
        owner = null
        if (sounding && current != null) stopTone(current)
        sounding = false
    }

    private fun startNext(target: T): Boolean {
        if (!isEligible(target)) {
            cancel()
            return false
        }
        val digit = pending.removeFirstOrNull() ?: run {
            owner = null
            return true
        }
        if (!startTone(target, digit)) {
            cancel()
            return false
        }
        sounding = true
        after(toneMs) {
            stopTone(target)
            sounding = false
            // Even with nothing queued yet, a digit arriving just after stop needs the gap.
            after(gapMs) { startNext(target) }
        }
        return true
    }

    private fun after(delay: Long, task: () -> Unit) {
        val expected = ++generation
        cancelTimer = schedule(delay) {
            if (generation == expected) {
                cancelTimer = null
                task()
            }
        }
    }
}
