package com.shomer.phone.dpad

/** Do not swallow arrows when the proposed row rejected focus and the page could not move. */
internal inline fun stepPageWithFocusFallback(
    requestNearbyFocus: () -> Boolean,
    scrollOneStep: () -> Boolean,
    recoverOffscreenFocus: () -> Unit
): Boolean {
    if (requestNearbyFocus()) return true
    if (!scrollOneStep()) return false
    recoverOffscreenFocus()
    return true
}
