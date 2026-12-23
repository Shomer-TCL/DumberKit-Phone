package com.shomer.phone.helpers

/**
 * What holding a digit does. [typed] is the dial pad text after the held key's own press typed its digit,
 * so hold 2 in an empty dial pad gives "2", and typing 2 then holding 2 gives "22".
 * 1 alone is the voicemail; 2 to 99 are speed dial slots; anything else is no shortcut.
 */
internal object SpeedDialCode {
    sealed class Hold {
        object Voicemail : Hold()
        data class Dial(val slot: Int) : Hold()
        data class OfferToSet(val slot: Int) : Hold()
        object None : Hold()
    }

    fun slotOf(typed: String): Int? {
        if (typed.isEmpty() || typed.length > 2 || typed[0] == '0' || typed.any { it !in '0'..'9' }) return null
        return typed.toInt().takeIf { it in MIN_SPEED_DIAL_CODE..MAX_SPEED_DIAL_CODE }
    }

    fun onHold(typed: String, isSet: (Int) -> Boolean): Hold {
        if (typed == "1") return Hold.Voicemail
        val slot = slotOf(typed) ?: return Hold.None
        return if (isSet(slot)) Hold.Dial(slot) else Hold.OfferToSet(slot)
    }
}

/**
 * Typing a slot number on the speed dial list: one digit goes to that slot (2-9), a second digit typed soon
 * after goes to the two-digit slot (4 then 7 -> 47; 1 then 5 -> 15).
 */
internal class SpeedDialSlotJump(private val windowMs: Long = 1500L) {
    private var first = -1
    private var firstAt = 0L

    fun digit(digit: Int, now: Long): Int? {
        if (digit !in 0..9) {
            first = -1
            return null
        }
        val pending = first
        if (pending in 1..9 && now - firstAt in 0..windowMs) {
            first = -1
            return pending * 10 + digit
        }
        if (digit == 0) {
            first = -1
            return null
        }
        first = digit
        firstAt = now
        return digit.takeIf { it >= MIN_SPEED_DIAL_CODE }
    }
}
