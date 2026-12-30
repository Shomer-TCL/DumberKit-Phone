package com.shomer.phone.helpers

/** Main-thread projection authority. Retaining a large snapshot in memory is not required
 * to remember that a prior generation was published to an active screen. */
internal class ContactProjectionEpoch {
    @Volatile var generation = 0L
        private set
    @Volatile var source = 0L
        private set
    private var published = false

    data class Completion(val generation: Long, val revokedPrevious: Boolean)

    fun suspendProjection() {
        generation++
        published = false
    }

    fun invalidate() {
        suspendProjection()
        source++
    }

    fun complete(request: Long, available: Boolean, sameSnapshot: Boolean): Completion? {
        if (request != generation) return null
        val replaced = published && (!available || !sameSnapshot)
        if (replaced) generation++
        published = available
        return Completion(generation, replaced)
    }
}
