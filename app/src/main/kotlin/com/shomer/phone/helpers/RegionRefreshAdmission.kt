package com.shomer.phone.helpers

/** Allow one immediate reconciliation in a short region-churn window, then fail
 * closed rather than allowing a background/foreground observer reload loop. */
internal class RegionRefreshAdmission {
    private var lastRetry: Long? = null
    private var blockedUntil = 0L
    fun canLoad(now: Long): Boolean = now >= blockedUntil
    fun mismatch(now: Long): Boolean {
        val previous = lastRetry
        if (previous == null || now - previous >= 5_000L) {
            lastRetry = now
            return true
        }
        blockedUntil = now + 5_000L
        return false
    }
}
