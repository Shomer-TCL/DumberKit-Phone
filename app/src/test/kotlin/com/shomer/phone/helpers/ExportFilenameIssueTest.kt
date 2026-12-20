package com.shomer.phone.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExportFilenameIssueTest {
    @Test fun anEmptyNameGetsItsOwnErrorBeforeConsultingTheValidator() {
        assertEquals(ExportFilenameIssue.EMPTY, exportFilenameIssue("") { error("not needed") })
    }

    @Test fun anInvalidNameNeverGetsTreatedAsAccepted() {
        assertEquals(ExportFilenameIssue.INVALID, exportFilenameIssue("synthetic") { false })
    }

    @Test fun acceptedNameIsPassedToExistingValidatorUnchanged() {
        val name = "Synthetic  Call History"
        assertNull(exportFilenameIssue(name) { candidate -> candidate == name })
    }
}
