package com.shomer.phone.helpers

import android.content.pm.PackageManager
import org.junit.Assert.*
import org.junit.Test

class CallPrivilegesTest {
    private fun grants(vararg granted: String): (String) -> Int = { permission ->
        if (permission in granted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
    }

    @Test fun ordinaryInstallDoesNotGetPlatformCapabilitiesFromMicPermission() {
        val context = grants("android.permission.RECORD_AUDIO")
        assertFalse(CallPrivileges.canCaptureCallAudio(context))
        assertFalse(CallPrivileges.canWriteSecureSettings(context))
    }

    @Test fun grantedPlatformCapabilitiesAreIndependent() {
        var context = grants(CallPrivileges.CAPTURE_CALL_AUDIO)
        assertTrue(CallPrivileges.canCaptureCallAudio(context))
        assertFalse(CallPrivileges.canWriteSecureSettings(context))

        context = grants(CallPrivileges.WRITE_SECURE_SETTINGS)
        assertFalse(CallPrivileges.canCaptureCallAudio(context))
        assertTrue(CallPrivileges.canWriteSecureSettings(context))
    }
}
