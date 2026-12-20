package com.shomer.phone.helpers

/** Matched local physical key press, independent of Android long-press repeat delivery. */
internal class DialpadPress {
    private data class Pending(val key: OpeningDigitKey, val text: String, val actionable: Boolean)
    private var pending: Pending? = null

    fun begin(key: OpeningDigitKey, eventTime: Long, text: String, physicalOnly: Boolean = true) {
        pending = Pending(key, text, (!physicalOnly || key.deviceId >= 0) && key.downTime > 0 && key.downTime == eventTime)
    }

    fun cancel() { pending = null }

    fun owns(key: OpeningDigitKey) = pending?.key == key

    fun release(
        key: OpeningDigitKey, eventTime: Long, now: Long, text: String,
        active: Boolean, canceled: Boolean, minimumAge: Long
    ): Boolean {
        val captured = pending ?: return false
        if (key != captured.key) return false
        pending = null
        return captured.actionable && active && !canceled && captured.text == text &&
            eventTime - key.downTime in minimumAge..DialpadOpeningHandoff.MAX_HOLD_MS &&
            now - eventTime in 0..1_250L
    }
}
