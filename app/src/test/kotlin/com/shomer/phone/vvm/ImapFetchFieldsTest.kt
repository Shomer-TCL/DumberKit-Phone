package com.shomer.phone.vvm

import org.junit.Assert.*
import org.junit.Test

class ImapFetchFieldsTest {
    @Test fun topLevelIdentityAndReorderedLiteralTail() {
        val fields = ImapFetchFields.parse("* 1 FETCH (BODY[HEADER.FIELDS (DATE FROM)] {32} BODYSTRUCTURE ((\"AUDIO\" AMR (NAME \"UID 999 FLAGS (\\\\Deleted)\"))) RFC822.SIZE 100 UID 12 FLAGS (\\Seen) INTERNALDATE \"1-Jan-2027 12:00:00 +0000\")")
        assertEquals("12", fields["UID"])
        assertEquals(setOf("\\SEEN"), ImapFetchFields.flags(fields))
        assertEquals("{32}", fields["BODY[HEADER.FIELDS (DATE FROM)]"])
        assertEquals("100", fields["RFC822.SIZE"])
    }
    @Test fun untrustedNestedIdentityAndDuplicateFieldsCannotStandInForUid() {
        assertNull(ImapFetchFields.parse("* 1 FETCH (BODYSTRUCTURE ((AUDIO AMR (NAME \"UID 12\"))) FLAGS ())")["UID"])
        assertThrows(java.io.IOException::class.java) { ImapFetchFields.parse("* 1 FETCH (UID 12 UID 21 FLAGS ())") }
        assertThrows(java.io.IOException::class.java) { ImapFetchFields.parse("* 1 FETCH (UID 12 FLAGS () BODY[] {12}") }
    }
}
