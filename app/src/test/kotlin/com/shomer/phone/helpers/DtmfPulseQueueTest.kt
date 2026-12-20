package com.shomer.phone.helpers

import org.junit.Assert.*
import org.junit.Test

class DtmfPulseQueueTest {
    private data class Job(val at: Long, val callback: () -> Unit, var canceled: Boolean = false)
    private class Timeline {
        var now = 0L
        val jobs = mutableListOf<Job>()
        fun schedule(delay: Long, action: () -> Unit): () -> Unit {
            val job = Job(now + delay, action)
            jobs.add(job)
            return { job.canceled = true }
        }
        fun until(time: Long) {
            while (true) {
                val next = jobs.filter { it.at <= time }.minByOrNull { it.at } ?: break
                jobs.remove(next)
                now = next.at
                // Simulate even a canceled callback already dequeued by the scheduler.
                next.callback()
            }
            now = time
        }
    }

    private class Fixture {
        val timeline = Timeline()
        val first = Any()
        val second = Any()
        var primary: Any? = first
        var canSend = true
        var startWorks = true
        val events = mutableListOf<String>()
        private fun name(call: Any) = if (call === first) "A" else "B"
        val queue = DtmfPulseQueue(
            toneMs = 150,
            gapMs = 70,
            schedule = timeline::schedule,
            isEligible = { call: Any -> call === primary && canSend },
            startTone = { call, digit ->
                if (startWorks) events.add("${timeline.now} start ${name(call)} $digit")
                startWorks
            },
            stopTone = { call -> events.add("${timeline.now} stop ${name(call)}") },
            maxPending = 2
        )
    }

    @Test fun fastDigitsPlayFullPulsesWithGaps() = with(Fixture()) {
        assertTrue(queue.enqueue(first, '1'))
        timeline.until(40)
        assertTrue(queue.enqueue(first, '2'))
        timeline.until(75)
        assertTrue(queue.enqueue(first, '#'))
        timeline.until(600)
        assertEquals(listOf("0 start A 1", "150 stop A", "220 start A 2", "370 stop A",
            "440 start A #", "590 stop A"), events)
    }

    @Test fun primarySwapStopsOldToneAndCannotStopNewToneEarly() = with(Fixture()) {
        assertTrue(queue.enqueue(first, '1'))
        assertTrue(queue.enqueue(first, '9'))
        timeline.until(50)
        primary = second
        queue.retainOnly(second)
        assertTrue(queue.enqueue(second, '2'))
        timeline.until(250)
        assertEquals(listOf("0 start A 1", "50 stop A", "50 start B 2", "200 stop B"), events)
    }

    @Test fun holdOrTeardownDiscardsPendingDigits() = with(Fixture()) {
        assertTrue(queue.enqueue(first, '1'))
        assertTrue(queue.enqueue(first, '2'))
        timeline.until(160)
        canSend = false
        queue.retainOnly(first)
        queue.cancel()
        timeline.until(500)
        assertFalse(queue.enqueue(first, '3'))
        assertEquals(listOf("0 start A 1", "150 stop A"), events)
    }

    @Test fun boundsQueueAndRejectsInvalidOrFailedStartTones() = with(Fixture()) {
        startWorks = false
        assertFalse(queue.enqueue(first, '0'))
        assertFalse(queue.enqueue(first, '+'))
        startWorks = true
        assertTrue(queue.enqueue(first, '1'))
        assertTrue(queue.enqueue(first, '2'))
        assertTrue(queue.enqueue(first, '3'))
        assertFalse(queue.enqueue(first, '4'))
        assertFalse(queue.enqueue(second, '4'))
        timeline.until(700)
        assertEquals(3, events.count { " start " in it })
    }
}
