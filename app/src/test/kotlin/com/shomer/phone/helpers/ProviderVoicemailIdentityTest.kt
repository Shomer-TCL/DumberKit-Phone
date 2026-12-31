package com.shomer.phone.helpers

import android.provider.VoicemailContract
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderVoicemailIdentityTest {
    @Test fun selectionIncludesSourceAndAccountWithBoundValues() {
        val id = ProviderVoicemailIdentity(42L, "number", "source", "uid", "component", "account")
        val selection = id.selection()
        listOf(VoicemailContract.Voicemails.DATE, VoicemailContract.Voicemails.NUMBER,
            VoicemailContract.Voicemails.SOURCE_PACKAGE, VoicemailContract.Voicemails.SOURCE_DATA,
            VoicemailContract.Voicemails.PHONE_ACCOUNT_COMPONENT_NAME,
            VoicemailContract.Voicemails.PHONE_ACCOUNT_ID).forEach {
            assertTrue(selection.clause.contains("$it = ?"))
        }
        assertTrue(selection.clause.contains("${VoicemailContract.Voicemails.DELETED} = 0"))
        assertArrayEquals(arrayOf("42", "number", "source", "uid", "component", "account"), selection.arguments)
    }

    @Test fun absentAndEmptyValuesRemainDistinct() {
        val id = ProviderVoicemailIdentity(42L, null, "source", "", null, null)
        val selection = id.selection()
        assertTrue(selection.clause.contains("${VoicemailContract.Voicemails.NUMBER} IS NULL"))
        assertTrue(selection.clause.contains("${VoicemailContract.Voicemails.PHONE_ACCOUNT_ID} IS NULL"))
        assertTrue(selection.clause.contains("${VoicemailContract.Voicemails.SOURCE_DATA} = ?"))
        assertArrayEquals(arrayOf("42", "source", ""), selection.arguments)
    }

    @Test fun maliciousFieldIsDataNotSqlOrLogText() {
        val payload = "' OR 1=1 --"
        val id = ProviderVoicemailIdentity(42L, null, "source", payload, null, null)
        assertFalse(id.selection().clause.contains(payload))
        assertTrue(id.selection().arguments.contains(payload))
        assertFalse(id.toString().contains(payload))
    }
}
