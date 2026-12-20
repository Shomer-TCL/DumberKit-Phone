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
}
