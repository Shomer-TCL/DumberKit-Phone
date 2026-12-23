package com.shomer.phone.helpers

import android.os.SystemClock
import android.provider.CallLog.Calls

internal fun missedDestination(number: String?): String? {
    val source = number?.trim()?.takeIf { it.length in 1..64 && !it.startsWith('-') } ?: return null
    if (source.any { it !in "0123456789+-(). " }) return null
    val compact = source.filter { it == '+' || it in '0'..'9' }
    return compact.takeIf { it.matches(Regex("\\+?[0-9]{1,32}")) }
}

/** An unread missed call; the number only when the caller shows it. */
internal data class MissedRow(val id: Long, val destination: String?)

internal data class MissedCard(val count: Int, val number: String?)

/**
 * What the card says. The unread rows are right when Telecom's reported call is among them (at a start of the phone
 * it reports them newest first, one by one); its own total can be stale. The number is there only for a single call.
 */
internal fun missedCard(reported: Int, reportedNumber: String?, unread: List<MissedRow>): MissedCard =
    if (unread.none { it.destination == reportedNumber }) MissedCard(reported, null)
    else MissedCard(unread.size, unread.singleOrNull()?.destination)

/**
 * The calls a card or a shown history covers: every unread missed call up to this row ID. Row IDs only grow, also when
 * the clock is changed or a call that rang earlier is logged later. A card shown before its rows were read has no ID;
 * it covers what was in the call log at [shownAt].
 */
internal data class MissedCover(val newestId: Long, val shownAt: Long) {
    fun selection(): Pair<String, Array<String>> {
        val missed = Calls.MISSED_TYPE.toString()
        return if (newestId > 0) "$UNREAD_MISSED AND ${Calls._ID} <= ?" to arrayOf(missed, newestId.toString())
        else "$UNREAD_MISSED AND ${Calls.DATE} <= ? AND ${Calls.LAST_MODIFIED} <= ?" to
            arrayOf(missed, shownAt.toString(), shownAt.toString())
    }

    private companion object {
        const val UNREAD_MISSED = "${Calls.TYPE} = ? AND ${Calls.NEW} = 1 AND (${Calls.IS_READ} IS NULL OR ${Calls.IS_READ} = 0)"
    }
}

/**
 * After a call the history can be in front by itself, with nobody looking (it was open when the call came in).
 * Then its calls count as seen only once a key is pressed, the app is opened, or its screen comes up again later
 * (from the home screen, or by opening the flip). Main thread only.
 */
internal class HistoryPresence(private val now: () -> Long) {
    var isPresent = true
        private set
    private var lastCallAt = 0L

    fun callCameOrWent() {
        isPresent = false
        lastCallAt = now()
    }

    fun userIsHere() { isPresent = true }

    /** The closing call screen brings the history up at once; anything later is the user. */
    fun screenCameUp() {
        if (now() - lastCallAt > AFTER_CALL_MS) isPresent = true
    }

    private companion object {
        const val AFTER_CALL_MS = 5_000L
    }
}

internal val HistoryViewer = HistoryPresence(SystemClock::elapsedRealtime)
