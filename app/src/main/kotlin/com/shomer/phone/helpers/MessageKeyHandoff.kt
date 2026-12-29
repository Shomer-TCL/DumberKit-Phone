package com.shomer.phone.helpers

/** First real window departure owns the selection. Teardown cannot reinterpret
 * a removed suggestion as raw digits. Memory-only, bounded and one-shot. */
internal class MessageKeyHandoff<T : Any>(private val maxAgeMs: Long = 5_000L) {
    private data class Captured<T>(val target: T, val at: Long)
    private var capture: Captured<T>? = null
    private var claimed = false

    fun remember(target: T, now: Long): Boolean {
        if (claimed || capture != null) return false
        capture = Captured(target, now)
        return true
    }

    fun claim(active: T?, now: Long): T? {
        if (claimed) return null
        claimed = true
        val saved = capture
        capture = null
        return if (saved != null) saved.target.takeIf { now - saved.at in 0..maxAgeMs } else active
    }

    fun expire(now: Long) {
        if (capture?.let { now - it.at !in 0..maxAgeMs } == true) {
            capture = null
            claimed = true
        }
    }

    fun reset() { capture = null; claimed = false }
}
