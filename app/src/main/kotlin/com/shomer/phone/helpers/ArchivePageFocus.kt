package com.shomer.phone.helpers

/** A load may move keypad focus only once and only until the user navigates again. */
internal class ArchivePageFocus {
    enum class Destination { FIRST_ROW, RETRY, CLOSE }

    private var generation = 0L
    private var pending: Long? = null

    fun begin(): Long = (++generation).also { pending = it }

    fun cancel() { pending = null }

    fun take(request: Long, hasRows: Boolean, canRetry: Boolean): Destination? {
        if (pending != request) return null
        cancel()
        return when {
            hasRows -> Destination.FIRST_ROW
            canRetry -> Destination.RETRY
            else -> Destination.CLOSE
        }
    }
}
