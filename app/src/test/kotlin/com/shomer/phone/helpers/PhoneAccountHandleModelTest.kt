package com.shomer.phone.helpers

import com.shomer.phone.models.PhoneAccountHandleModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneAccountHandleModelTest {
    @Test fun theRememberedSimIsStoredUnderFixedNames() {
        val model = PhoneAccountHandleModel("com.android.phone", "com.android.services.telephony.TelephonyConnectionService", "8901")
        val json = """{"packageName":"com.android.phone","className":"com.android.services.telephony.TelephonyConnectionService","id":"8901"}"""
        assertEquals(json, model.toJson())
        assertEquals(model, PhoneAccountHandleModel.fromJson(json))
    }

    @Test fun anythingIncompleteCountsAsNothingRemembered() {
        for (bad in listOf(null, "", "{", "[]", "{}", """{"a":"com.android.phone","b":"x","c":"1"}""", """{"packageName":null}"""))
            assertNull(bad, PhoneAccountHandleModel.fromJson(bad))
    }
}
