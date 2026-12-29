package com.shomer.phone.helpers

/** Provisional public authorization is measured from the raw provider proof, not from
 * activity entry or a later companion query. It cannot outlive its exact generation. */
internal data class PublicWarmLease(val generation: Long, val verifiedAt: Long) {
    val expiresAt: Long get() = verifiedAt + MAX_AGE_MS
    companion object { const val MAX_AGE_MS = 3_000L }
    fun active(now: Long, currentGeneration: Long): Boolean =
        verifiedAt > 0L && currentGeneration == generation && now >= verifiedAt && now < expiresAt
}
