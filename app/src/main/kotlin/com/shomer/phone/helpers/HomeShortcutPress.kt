package com.shomer.phone.helpers

/** Same-screen key ownership for keypad actions that commit on release. */
internal class HomeShortcutPress<T : Any> {
    private data class Pending<T>(val key: OpeningDigitKey, val target: T)
    private var pending: Pending<T>? = null

    fun reset() { pending = null }
    fun owns(key: OpeningDigitKey): Boolean = pending?.key == key

    fun arm(key: OpeningDigitKey, eventTime: Long, target: T, active: Boolean, canceled: Boolean) {
        pending = if (active && !canceled && key.downTime > 0 && eventTime == key.downTime)
            Pending(key, target) else null
    }

    fun release(key: OpeningDigitKey, eventTime: Long, now: Long, target: T, active: Boolean, canceled: Boolean): Boolean {
        val expected = pending ?: return false
        if (key != expected.key) return false
        reset()
        return active && !canceled && expected.target == target && eventTime >= key.downTime &&
            now - eventTime in 0..1_250L
    }
}
