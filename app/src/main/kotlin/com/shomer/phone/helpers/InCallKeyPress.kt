package com.shomer.phone.helpers

/** An option key release cannot act in a different call, focus window, or key press. */
internal class InCallKeyPress {
    private data class Press(val device: Int, val code: Int, val time: Long, val session: Long)
    private var press: Press? = null

    fun arm(device: Int, code: Int, time: Long, session: Long) {
        press = Press(device, code, time, session)
    }

    fun release(device: Int, code: Int, time: Long, session: Long, canceled: Boolean): Boolean {
        val expected = press
        if (expected?.device == device && expected.code == code) press = null
        return !canceled && expected == Press(device, code, time, session)
    }

    fun reset() { press = null }
}
