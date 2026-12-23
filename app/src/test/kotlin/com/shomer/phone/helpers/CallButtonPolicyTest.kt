package com.shomer.phone.helpers

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallButtonPolicyTest {
    @Test fun theShomerHomeScreenOpensRecentCallsOrTheCallScreen() {
        assertTrue(CallButtonPolicy.opens("com.shomer.launcher", "com.shomer.launcher"))
        assertTrue(CallButtonPolicy.opens("com.shomer.launcher", null))
        assertTrue(CallButtonPolicy.opens("com.shomer.launcher", "android"))
    }

    @Test fun theCurrentHomeAppCountsAsTheHomeScreen() {
        assertTrue(CallButtonPolicy.opens("com.android.launcher3", "com.android.launcher3"))
    }

    @Test fun anyOtherAppOrUnknownSenderDoesNothing() {
        assertFalse(CallButtonPolicy.opens("com.shomer.messages", "com.shomer.launcher"))
        assertFalse(CallButtonPolicy.opens("com.android.settings", "com.shomer.launcher"))
        assertFalse(CallButtonPolicy.opens("com.android.shell", "com.shomer.launcher"))
        assertFalse(CallButtonPolicy.opens("com.shomer.phone", "com.shomer.launcher"))
        assertFalse(CallButtonPolicy.opens(null, "com.shomer.launcher"))
        assertFalse(CallButtonPolicy.opens("", "com.shomer.launcher"))
        // no home chosen: Android's chooser is not a home screen
        assertFalse(CallButtonPolicy.opens("android", "android"))
        assertFalse(CallButtonPolicy.opens("com.android.launcher3", null))
    }

    @Test fun callButtonRunsInItsOwnTaskSoOtherAppsDoNotBringPhoneForward() {
        val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
            .first { it.isFile }.readText()
        val entry = manifest.substringAfter("android:name=\".activities.CallButtonActivity\"").substringBefore(">")
        assertTrue(entry.contains("android:taskAffinity=\"\""))
        assertTrue(entry.contains("android:noHistory=\"true\""))
    }
}
