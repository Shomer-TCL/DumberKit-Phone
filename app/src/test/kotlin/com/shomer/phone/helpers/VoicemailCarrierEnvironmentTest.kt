package com.shomer.phone.helpers

import android.telephony.TelephonyManager
import com.shomer.phone.helpers.VoicemailCarrierEnvironment as Env
import org.junit.Assert.assertEquals
import org.junit.Test

class VoicemailCarrierEnvironmentTest {
    @Test fun protocolsAndPrefixesNeverReturnUnknownValues() {
        assertEquals("none exposed", Env.protocol(null))
        assertEquals("OMTP", Env.protocol("vvm_type_omtp"))
        assertEquals("CVVM", Env.protocol("vvm_type_cvvm"))
        assertEquals("VVM3", Env.protocol("vvm_type_vvm3"))
        assertEquals("other", Env.protocol("private-id-123"))
        assertEquals("not configured", Env.prefix(""))
        assertEquals("Verizon VVM", Env.prefix("//VZWVVM"))
        assertEquals("standard VVM", Env.prefix("//VVM"))
        assertEquals("other configured", Env.prefix("not-allowed-123"))
    }

    @Test fun ownerCategoriesNeverReturnRawPackageNames() {
        val self = "com.shomer.phone"
        val system = "example.system.dialer"
        val configured = setOf("private.carrier.handler")
        assertEquals("none returned", Env.owner(null, self, system, configured))
        assertEquals("Shomer Phone", Env.owner(self, self, system, configured))
        assertEquals("original dialer", Env.owner("com.android.dialer", self, system, configured))
        assertEquals("system dialer", Env.owner(system, self, system, configured))
        assertEquals("configured carrier handler", Env.owner("private.carrier.handler", self, system, configured))
        assertEquals("other handler", Env.owner("private.package.id", self, system, configured))
    }

    @Test fun radioAndDataStatesUseFixedCategories() {
        assertEquals("LTE", Env.radio(TelephonyManager.NETWORK_TYPE_LTE))
        assertEquals("IWLAN", Env.radio(TelephonyManager.NETWORK_TYPE_IWLAN))
        assertEquals("2G", Env.radio(TelephonyManager.NETWORK_TYPE_CDMA))
        assertEquals("3G", Env.radio(TelephonyManager.NETWORK_TYPE_EVDO_A))
        assertEquals("NR", Env.radio(TelephonyManager.NETWORK_TYPE_NR))
        assertEquals("other", Env.radio(Int.MAX_VALUE))
        assertEquals("connected", Env.dataState(TelephonyManager.DATA_CONNECTED))
        assertEquals("other", Env.dataState(Int.MAX_VALUE))
    }
}
