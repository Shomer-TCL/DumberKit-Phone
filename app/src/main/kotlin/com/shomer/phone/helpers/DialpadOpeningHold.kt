package com.shomer.phone.helpers

import android.view.KeyEvent
import java.util.UUID

/** Physical identity shared by DOWN, repeat, and UP across the two activity windows. */
internal data class OpeningDigitKey(
    val keyCode: Int,
    val deviceId: Int,
    val scanCode: Int,
    val source: Int,
    val downTime: Long
) {
    val digit: Char? get() =
        if (keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) '0' + (keyCode - KeyEvent.KEYCODE_0) else null

    companion object {
        fun from(event: KeyEvent) =
            OpeningDigitKey(event.keyCode, event.deviceId, event.scanCode, event.source, event.downTime)
    }
}

/** Lives on the main thread. An exported ACTION_DIAL intent alone cannot authorize a held key. */
internal class DialpadOpeningHandoff(private val tokenFactory: () -> String = { UUID.randomUUID().toString() }) {
    private var offered: Pair<String, OpeningDigitKey>? = null

    fun offer(key: OpeningDigitKey, eventTime: Long): String? {
        offered = null
        if (key.digit == null || key.deviceId < 0 || key.downTime <= 0 || eventTime != key.downTime) return null
        return tokenFactory().also { offered = it to key }
    }

    fun claim(token: String?, text: String, now: Long): OpeningDigitKey? {
        val (expected, key) = offered ?: return null
        if (token != expected) return null
        offered = null
        return key.takeIf { text == it.digit.toString() && now - it.downTime in 0..MAX_HOLD_MS }
    }

    companion object {
        const val EXTRA_TOKEN = "com.shomer.phone.extra.DIALPAD_OPENING_HOLD"
        const val MAX_HOLD_MS = 8_000L
        val shared = DialpadOpeningHandoff()
    }
}

/** Never synthesize a long press. Only the matching physical release can commit the shortcut. */
internal class DialpadOpeningHold {
    enum class Decision { PASS, CONSUME, COMMIT_HOLD }

    private var key: OpeningDigitKey? = null

    fun arm(opening: OpeningDigitKey?) { key = opening }
    fun cancel() { key = null }

    fun onKey(
        input: OpeningDigitKey,
        action: Int,
        repeatCount: Int,
        canceled: Boolean,
        eventTime: Long,
        now: Long,
        holdTimeoutMs: Long,
        text: String,
        windowFocused: Boolean
    ): Decision {
        val opening = key ?: return Decision.PASS
        if (input != opening) {
            if (action == KeyEvent.ACTION_DOWN || input.keyCode == opening.keyCode) cancel()
            return Decision.PASS
        }
        if (action == KeyEvent.ACTION_DOWN) {
            // The launching Activity already put the first digit in the field.
            if (repeatCount == 0 || canceled || !windowFocused || now - opening.downTime !in 0..DialpadOpeningHandoff.MAX_HOLD_MS) cancel()
            return Decision.CONSUME
        }
        if (action != KeyEvent.ACTION_UP) return Decision.PASS
        cancel()
        val heldMs = eventTime - opening.downTime
        return if (!canceled && windowFocused && text == opening.digit.toString() &&
            heldMs in holdTimeoutMs..DialpadOpeningHandoff.MAX_HOLD_MS && now - eventTime in 0..MAX_DISPATCH_LAG_MS
        ) Decision.COMMIT_HOLD else Decision.CONSUME
    }

    private companion object {
        const val MAX_DISPATCH_LAG_MS = 1_250L
    }
}
