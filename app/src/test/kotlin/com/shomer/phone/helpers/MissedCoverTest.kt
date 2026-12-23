package com.shomer.phone.helpers

import org.junit.Assert.*
import org.junit.Test

class MissedCoverTest {
    @Test fun aReadCardCoversRowsUpToItsNewestAndNotByTime() {
        val (selection, args) = MissedCover(7, 1000).selection()
        assertTrue(selection.endsWith("AND _id <= ?"))
        assertTrue(selection.contains("new = 1"))
        assertFalse(selection.contains("date"))
        assertArrayEquals(arrayOf("3", "7"), args)
    }

    @Test fun aCardWithoutARowCoversOnlyWhatWasLoggedWhenItWasShown() {
        val (selection, args) = MissedCover(0, 1000).selection()
        assertTrue(selection.endsWith("AND date <= ? AND last_modified <= ?"))
        assertArrayEquals(arrayOf("3", "1000", "1000"), args)
    }

    @Test fun theCardCountsTheUnseenCallsAndNotTelecomsOldTotal() {
        assertEquals(MissedCard(1, "222"), missedCard(4, "222", listOf(MissedRow(9, "222"))))
        // At a start of the phone the last report carries the oldest call.
        val rows = listOf(MissedRow(9, "333"), MissedRow(8, null), MissedRow(7, "111"))
        assertEquals(MissedCard(3, null), missedCard(3, "111", rows))
    }

    @Test fun aPrivateCallHasNoNumber() {
        assertEquals(MissedCard(1, null), missedCard(1, null, listOf(MissedRow(9, null))))
        // Telecom hands over a number that the call log says is not to be shown.
        assertEquals(MissedCard(1, null), missedCard(1, "222", listOf(MissedRow(9, null))))
    }

    @Test fun aCallThatIsNotInTheLogKeepsTelecomsCount() {
        assertEquals(MissedCard(2, null), missedCard(2, "222", listOf(MissedRow(9, "111"))))
    }

    @Test fun historyLeftOpenDuringACallIsNotSeenUntilSomebodyIsThere() {
        var now = 100_000L
        val viewer = HistoryPresence { now }
        assertTrue(viewer.isPresent)
        viewer.callCameOrWent()
        now += 1_000
        viewer.screenCameUp() // the call screen closed
        assertFalse(viewer.isPresent)
        now += 60_000
        assertFalse(viewer.isPresent)
        viewer.screenCameUp() // the flip was opened
        assertTrue(viewer.isPresent)
        viewer.callCameOrWent()
        viewer.userIsHere()
        assertTrue(viewer.isPresent)
    }
}
