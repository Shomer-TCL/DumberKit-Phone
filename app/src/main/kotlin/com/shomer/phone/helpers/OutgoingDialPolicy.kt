package com.shomer.phone.helpers

/** Bounded syntax for dialable tel targets; never treat external context or a URI as dial digits. */
internal object OutgoingDialPolicy {
    private const val MAX_RAW = 512
    private const val MAX_DIAL = 128

    data class Number(val dial: String, val network: String, val postDial: String)

    fun parse(value: String?): Number? {
        if (value == null || value.length !in 1..MAX_RAW || value.trim() in setOf("-1", "-2", "-3")) return null
        val clean = StringBuilder()
        for (ch in value) {
            val digit = Character.digit(ch, 10)
            when {
                digit >= 0 -> clean.append('0' + digit)
                ch in "+*#,;" -> clean.append(ch)
                ch in " -().\u00a0\u2007\u202f" -> Unit
                else -> return null
            }
            if (clean.length > MAX_DIAL) return null
        }
        val whole = clean.toString()
        val split = whole.indexOfFirst { it == ',' || it == ';' }
        val network = if (split < 0) whole else whole.substring(0, split)
        val postDial = if (split < 0) "" else whole.substring(split)
        if (network.none { it in '0'..'9' || it == '*' || it == '#' } ||
            network.drop(1).contains('+') || '+' in postDial) return null
        return Number(whole, network, postDial)
    }

    /** A switch of foreground, restored value, or external prefill cannot become a keypad command. */
    class LocalComposition {
        private var keypadOnly = false

        fun replace(previous: String, fromPhysicalKey: Boolean): Boolean {
            keypadOnly = fromPhysicalKey && (previous.isEmpty() || keypadOnly)
            return keypadOnly
        }

        fun reset() { keypadOnly = false }
    }

    enum class Mode { AUTOMATIC, CHOOSE, EXACT }
    enum class Action { SELECT, USE, NONE, STALE }
    data class Decision<T>(val action: Action, val selected: T? = null)

    /** The exact requested/remembered line is never silently replaced, even if only one remains. */
    fun <T> resolve(eligible: List<T>, mode: Mode, explicit: T?, remembered: T?,
        appDefault: T?, system: T?, askAlways: Boolean): Decision<T> {
        val current = eligible.distinct()
        if (mode == Mode.EXACT) return if (explicit != null && explicit in current)
            Decision(Action.USE, explicit) else Decision(Action.STALE)
        if (current.isEmpty()) return Decision(Action.NONE)
        if (mode == Mode.CHOOSE) return Decision(Action.SELECT)
        if (remembered != null) return if (remembered in current) Decision(Action.USE, remembered)
            else Decision(Action.SELECT)
        if (askAlways && current.size > 1) return Decision(Action.SELECT)
        if (appDefault != null) return if (appDefault in current) Decision(Action.USE, appDefault)
            else Decision(Action.SELECT)
        if (system != null && system in current) return Decision(Action.USE, system)
        if (system != null) return Decision(Action.SELECT)
        return if (current.size == 1) Decision(Action.USE, current.single()) else Decision(Action.SELECT)
    }
}

/** One-use authorization is memory-only and is consumed even by a mismatched receiver. */
internal class OutgoingRequestVault<T>(
    private val monotonicMs: () -> Long, private val nextToken: () -> String
) {
    private data class Entry<T>(val number: String, val offeredAt: Long, val payload: T)
    private val entries = LinkedHashMap<String, Entry<T>>()
    private val maxAge = 5_000L

    @Synchronized
    fun offer(number: String, payload: T): String {
        val now = monotonicMs()
        entries.entries.removeAll { now - it.value.offeredAt !in 0..maxAge }
        if (entries.size >= 8) entries.remove(entries.keys.first())
        return nextToken().also { entries[it] = Entry(number, now, payload) }
    }

    @Synchronized
    fun claim(token: String, number: String): T? = entries.remove(token)?.takeIf {
        it.number == number && monotonicMs() - it.offeredAt in 0..maxAge
    }?.payload

    @Synchronized
    fun cancel(token: String) { entries.remove(token) }
}
