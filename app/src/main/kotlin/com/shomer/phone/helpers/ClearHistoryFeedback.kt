package com.shomer.phone.helpers

/** Bulk clear's failure flag is not a count of the rows that could not be checked. */
internal enum class ClearHistoryFeedback {
    ACCESS_REQUIRED, UNVERIFIED, PARTIAL, VERIFIED;

    companion object {
        fun from(permissionDenied: Boolean, failed: Int, deleted: Int): ClearHistoryFeedback = when {
            permissionDenied -> ACCESS_REQUIRED
            failed > 0 && deleted > 0 -> PARTIAL
            failed > 0 -> UNVERIFIED
            else -> VERIFIED
        }
    }
}
