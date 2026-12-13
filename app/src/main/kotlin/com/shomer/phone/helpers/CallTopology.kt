package com.shomer.phone.helpers

import android.telecom.Call

/** Telecom supplies a changing forest of root calls and conference children. */
internal object CallTopology {
    fun isLive(state: Int): Boolean = state != Call.STATE_DISCONNECTING && state != Call.STATE_DISCONNECTED

    fun <T : Any> rankedRoots(
        calls: List<T>, previous: T?, state: (T) -> Int, parent: (T) -> T?
    ): List<T> {
        val live = calls.filter { isLive(state(it)) }
        val roots = live.filter { candidate ->
            val owner = parent(candidate)
            owner == null || live.none { it === owner }
        }
        // A short inconsistent tree during a provider transition must not
        // make us forget the calls, even if every supplied node has a parent.
        return roots.ifEmpty { live }.sortedWith(
            compareBy<T> { rank(state(it)) }.thenBy { if (it === previous) 0 else 1 }
        )
    }

    /** Android Telecom may disconnect another live call if its hold capacity is not known. */
    fun canAnswerWithoutEnding(otherRoots: List<Pair<Int, Boolean>>): Boolean {
        if (otherRoots.isEmpty()) return true
        val (state, canHold) = otherRoots.singleOrNull() ?: return false
        return state == Call.STATE_HOLDING || (state == Call.STATE_ACTIVE && canHold)
    }

    private fun rank(state: Int): Int = when (state) {
        Call.STATE_RINGING -> 0
        Call.STATE_SELECT_PHONE_ACCOUNT, Call.STATE_DIALING, Call.STATE_CONNECTING -> 1
        Call.STATE_ACTIVE -> 2
        Call.STATE_HOLDING -> 3
        else -> 4
    }
}
