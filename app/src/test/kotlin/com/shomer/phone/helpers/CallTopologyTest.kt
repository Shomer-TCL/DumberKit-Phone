package com.shomer.phone.helpers

import android.telecom.Call
import org.junit.Assert.*
import org.junit.Test

class CallTopologyTest {
    private class Entry(val state: Int, val parent: Entry? = null)

    private fun ranked(vararg calls: Entry, previous: Entry? = null) =
        CallTopology.rankedRoots(calls.toList(), previous, { it.state }, { it.parent })

    @Test fun ringingRootOutranksConferenceAndItsChildren() {
        val conference = Entry(Call.STATE_ACTIVE)
        val childA = Entry(Call.STATE_ACTIVE, conference)
        val childB = Entry(Call.STATE_ACTIVE, conference)
        val incoming = Entry(Call.STATE_RINGING)
        assertEquals(listOf(incoming, conference),
            ranked(conference, childA, childB, incoming, previous = conference))
    }

    @Test fun moreThanTwoStandaloneCallsAndTerminalPrimaryCannotHideLiveCalls() {
        val ending = Entry(Call.STATE_DISCONNECTING)
        val removed = Entry(Call.STATE_DISCONNECTED)
        val dialing = Entry(Call.STATE_DIALING)
        val active = Entry(Call.STATE_ACTIVE)
        val held = Entry(Call.STATE_HOLDING)
        assertEquals(listOf(dialing, active, held),
            ranked(ending, removed, held, active, dialing, previous = ending))
        assertEquals(emptyList<Entry>(), ranked(ending, removed))
    }

    @Test fun lateConferenceParentAppearsAndGoesWithoutLosingSurvivingChild() {
        val ended = Entry(Call.STATE_DISCONNECTED)
        val child = Entry(Call.STATE_HOLDING, ended)
        assertEquals(listOf(child), ranked(ended, child, previous = ended))
    }

    @Test fun equalStatesPreservePreviousSelection() {
        val first = Entry(Call.STATE_ACTIVE)
        val second = Entry(Call.STATE_ACTIVE)
        assertEquals(listOf(second, first), ranked(first, second, previous = second))
    }

    @Test fun uncertainHoldCapacityNeverOffersOneTapAnswerFromShade() {
        assertTrue(CallTopology.canAnswerWithoutEnding(emptyList()))
        assertTrue(CallTopology.canAnswerWithoutEnding(listOf(Call.STATE_ACTIVE to true)))
        assertTrue(CallTopology.canAnswerWithoutEnding(listOf(Call.STATE_HOLDING to false)))
        assertFalse(CallTopology.canAnswerWithoutEnding(listOf(Call.STATE_ACTIVE to false)))
        assertFalse(CallTopology.canAnswerWithoutEnding(listOf(Call.STATE_CONNECTING to true)))
        assertFalse(CallTopology.canAnswerWithoutEnding(listOf(Call.STATE_ACTIVE to true, Call.STATE_HOLDING to true)))
    }
}
