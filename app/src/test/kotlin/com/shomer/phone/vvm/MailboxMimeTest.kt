package com.shomer.phone.vvm

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class MailboxMimeTest {
    private val key = VvmMailboxPolicy.MessageKey(42, 12)
    @Test fun safeMetadataNoExecutableCaller() {
        val headers = "From: Caller <+15551230000@carrier.test>\r\nDate: Thu, 31 Dec 2026 18:00:00 +0000\r\nContent-Duration: 5\r\n\r\n"
        val m = MailboxMime.metadata(headers.toByteArray(), key, false)!!
        assertEquals("+15551230000", m.number)
        assertEquals(5, m.durationSeconds)
        assertEquals(key, m.key)
        val malformed = headers.replace("+15551230000", "http://bad")
        assertEquals("", MailboxMime.metadata(malformed.toByteArray(), key, false)!!.number)
        assertNull(MailboxMime.metadata(headers.replace("31 Dec", "61 Dec").toByteArray(), key, false))
    }

    @Test fun onlyOneBoundedAudioPart() {
        val bytes = "#!AMR\n".toByteArray() + byteArrayOf(0, 1, 2)
        val encoded = Base64.getEncoder().encodeToString(bytes)
        val part = "--voice\r\nContent-Type: audio/amr\r\nContent-Transfer-Encoding: base64\r\n\r\n$encoded"
        val body = "Content-Type: multipart/voice-message; boundary=voice\r\n\r\nPreamble\r\n$part\r\n--voice--\r\n"
        val audio = MailboxMime.audio(body.toByteArray())!!
        assertArrayEquals(bytes, audio.bytes)
        assertEquals("audio/amr", audio.type)
        assertNull(MailboxMime.audio(body.replace("audio/amr", "text/html").toByteArray()))
        assertNull(MailboxMime.audio(body.replace("--voice--", "$part\r\n--voice--").toByteArray()))
        assertNull(MailboxMime.audio(body.replace("base64", "7bit").toByteArray()))
    }

    @Test fun standardDateVariantsAndSinglePartAudio() {
        val headers = "From: caller <15551230000@carrier.test>\r\nDate: 1 Jan 2027 09:00 +0000\r\n\r\n"
        assertNotNull(MailboxMime.metadata(headers.toByteArray(), key, false))
        assertNotNull(MailboxMime.metadata("From: 15551230000@carrier.test\r\n\r\n".toByteArray(), key, false, "\"1-Jan-2027 12:00:00 +0000\""))
        val bytes = "#!AMR\n".toByteArray() + byteArrayOf(0, 1, 2)
        val raw = "Content-Type: audio/amr\r\nContent-Transfer-Encoding: base64\r\n\r\n" + Base64.getEncoder().encodeToString(bytes) + "\r\n"
        assertArrayEquals(bytes, MailboxMime.audio(raw.toByteArray())!!.bytes)
        assertNull(MailboxMime.audio(raw.replace("audio/amr", "audio/wav").toByteArray()))
    }
}
