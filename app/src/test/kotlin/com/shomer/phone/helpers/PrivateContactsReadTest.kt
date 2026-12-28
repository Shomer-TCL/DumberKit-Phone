package com.shomer.phone.helpers

import com.shomer.phone.extensions.PrivateContactsRead
import com.shomer.phone.extensions.PrivateContactsStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateContactsReadTest {
    @Test fun unavailableAndDeniedAreNotSuccessfulEmptyPrivateProviderResults() {
        assertTrue(PrivateContactsRead(emptyList(), PrivateContactsStatus.ABSENT).readable)
        // Provider returns empty for both opt-out and absence of data, never a grant by package/signature alone.
        assertTrue(PrivateContactsRead(emptyList(), PrivateContactsStatus.READY).readable)
        assertFalse(PrivateContactsRead(emptyList(), PrivateContactsStatus.DENIED).readable)
        assertFalse(PrivateContactsRead(emptyList(), PrivateContactsStatus.ERROR).readable)
    }
}
