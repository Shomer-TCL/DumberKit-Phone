package com.shomer.phone.helpers

import org.junit.Assert.*
import org.junit.Test

class BackupLimitsTest {
    @Test fun exactUtf8LimitAndInvalidInputFailSafely() {
        val data = "ab-é-שלום".toByteArray(Charsets.UTF_8)
        assertEquals("ab-é-שלום", PortFiles.readBoundedText(data.inputStream(), data.size))
        assertThrows(PortFiles.FileTooLarge::class.java) {
            PortFiles.readBoundedText(data.inputStream(), data.size - 1)
        }
        assertTrue(runCatching {
            PortFiles.readBoundedText(byteArrayOf(0xC3.toByte()).inputStream(), 5)
        }.isFailure)
    }

    @Test fun boundedVCardSupportsEmailOnlyAndRejectsLongFoldedLine() {
        val source = "BEGIN:VCARD\r\nVERSION:3.0\r\nEMAIL:a@example.invalid\r\nEND:VCARD\r\n"
        assertEquals(listOf("a@example.invalid"), PortVcf.parse(source.byteInputStream()).single().emails)
        val oversized = "BEGIN:VCARD\nFN:" + "a".repeat(5000) + "\n " + "b".repeat(4000) + "\nEND:VCARD"
        assertThrows(PortFiles.FileTooLarge::class.java) { PortVcf.parse(oversized.byteInputStream()) }
    }
}
