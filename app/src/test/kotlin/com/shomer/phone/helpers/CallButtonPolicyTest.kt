package com.shomer.phone.helpers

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
}
