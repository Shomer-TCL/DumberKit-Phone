package com.shomer.phone.helpers

import java.util.UUID

/**
 * A digit held on the launcher's Home screen, handed in memory from [com.shomer.phone.activities.HomeShortcutActivity]
 * to the dial pad, which then does what holding that digit alone does there (1 voicemail, 2-9 the speed dial).
 * One offer at a time, claimed once, only within [MAX_AGE_MS]: a stale, replayed or forged dial pad intent
 * can never place a call by itself.
 */
internal class HomeHoldHandoff(private val tokenFactory: () -> String = { UUID.randomUUID().toString() }) {
    private class Offer(val token: String, val digit: Int, val at: Long)

    private var offered: Offer? = null

    fun offer(digit: Int, now: Long): String? {
        offered = null
        if (digit !in 1..9) return null
        return tokenFactory().also { offered = Offer(it, digit, now) }
    }

    fun claim(token: String?, now: Long): Int? {
        val offer = offered ?: return null
        if (token == null || token != offer.token) return null
        offered = null
        return offer.digit.takeIf { now - offer.at in 0..MAX_AGE_MS }
    }

    companion object {
        const val EXTRA_TOKEN = "com.shomer.phone.extra.HOME_HOLD"
        const val MAX_AGE_MS = 5_000L
        val shared = HomeHoldHandoff()
    }
}
