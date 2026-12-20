package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Test

class RecentBlockTargetsTest {
    @Test fun newSelectionCannotChangeTheNumbersAlreadyShownInConfirmation() {
        val selected = mutableListOf<String?>("5550100", "5550200")
        val targets = RecentBlockTargets.capture(selected)
        selected.clear()
        selected.add("5550300")

        assertEquals(listOf("5550100", "5550200"), targets.numbers)
        assertEquals(listOf("5550100", "5550200"), targets.eligible { false })
    }

    @Test fun knownExactNumbersAreDistinctAndEmergencyCheckStillRunsAtExecution() {
        val targets = RecentBlockTargets.capture(listOf("+15550100", null, "", "911", "+15550100"))
        assertEquals(listOf("+15550100", "911"), targets.numbers)
        assertEquals(listOf("+15550100"), targets.eligible { it == "911" })
    }
}
