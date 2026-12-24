package com.shomer.phone.helpers

import com.shomer.phone.models.SpeedDial
import org.junit.Assert.*
import org.junit.Test

class SpeedDialCodecTest {
    @Test fun restoresExactlyTheValidUniqueSlotsAndProtectsVoicemailSlot() {
        val result = SpeedDialCodec.decode("""[
            {"id":1,"number":"11"},
            {"id":2,"number":"+1 518 555 0123","displayName":"A"},
            {"id":4,"number":"1234"},
            {"id":4,"number":"5678"},
            {"id":5,"number":"unknown"},
            null
        ]""".trimIndent())
        assertTrue(result.needsReview)
        assertEquals((2..99).toList(), result.values.map { it.id })
        assertEquals("+15185550123", result.values.first().number)
        assertFalse(result.values.first { it.id == 4 }.isValid())
        assertFalse(result.values.first { it.id == 5 }.isValid())
    }

    @Test fun updatesOneChosenSlotWithoutErasingOtherUnrecognizedRows() {
        val original = """[{"id":2,"number":"12"},{"id":3,"number":"bad"}]"""
        val updated = SpeedDialCodec.update(original, listOf(SpeedDial(2, "+12,55", "Assigned")))!!
        val result = SpeedDialCodec.decode(updated)
        assertTrue(result.needsReview)
        assertEquals("+12,55", result.values.first().number)
        assertTrue(updated.contains("bad"))
        val cleared = SpeedDialCodec.update(updated, listOf(SpeedDial(2, "", "")))!!
        assertFalse(SpeedDialCodec.decode(cleared).values.first().isValid())
        assertNull(SpeedDialCodec.update("{broken", listOf(SpeedDial(2, "123", "A"))))
        assertNull(SpeedDialCodec.update("", listOf(SpeedDial(2, "*31#", "Code"))))
    }

    @Test fun twoDigitSlotsUpTo99AreStoredAndOldSingleDigitSlotsStillRead() {
        val old = """[{"id":2,"number":"5551234","displayName":"Mom"},{"id":9,"number":"5559876"}]"""
        val updated = SpeedDialCodec.update(old, listOf(SpeedDial(22, "5550022", "Office"), SpeedDial(99, "5550099", "")))!!
        val result = SpeedDialCodec.decode(updated)
        assertFalse(result.needsReview)
        assertEquals("5551234", result.values.first { it.id == 2 }.number)
        assertEquals("5559876", result.values.first { it.id == 9 }.number)
        assertEquals("5550022", result.values.first { it.id == 22 }.number)
        assertEquals("5550099", result.values.first { it.id == 99 }.number)
        assertNull(SpeedDialCodec.update(old, listOf(SpeedDial(100, "5550100", ""))))
        assertNull(SpeedDialCodec.update(old, listOf(SpeedDial(1, "5550001", ""))))
        assertTrue(SpeedDialCodec.decode("""[{"id":100,"number":"5550100"}]""").needsReview)
    }

    /** The stored names are a file format: the minified release build must write exactly these too. */
    @Test fun rowsAreStoredUnderFixedNames() {
        assertEquals("""[{"id":5,"number":"5551234","displayName":"Mom","type":2,"label":"Mobile"}]""",
            SpeedDialCodec.update("", listOf(SpeedDial(5, "5551234", "Mom", 2, "Mobile"))))
        assertEquals("""[{"id":6,"number":"5551235","displayName":""}]""",
            SpeedDialCodec.update("", listOf(SpeedDial(6, "5551235", ""))))
    }
}
