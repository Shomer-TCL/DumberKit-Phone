package com.shomer.phone.helpers

/**
 * Telecom placement acceptance is not the arrival of its asynchronous in-call
 * window. The exact submitted keypad is kept as the visual origin until it
 * actually stops; a newer draft must never be closed by an older submission.
 */
internal class OutgoingUiHandoff {
    private var submittedRevision: Long? = null

    enum class Acceptance { STALE, KEEP_VISIBLE, CLOSE_STOPPED }

    fun accept(expected: Long, current: Long, started: Boolean): Acceptance {
        if (expected != current) return Acceptance.STALE
        submittedRevision = expected
        return if (started) Acceptance.KEEP_VISIBLE else Acceptance.CLOSE_STOPPED
    }

    fun owns(revision: Long): Boolean = submittedRevision == revision

    fun clear() { submittedRevision = null }
}
