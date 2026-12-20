package com.shomer.phone.helpers

/** Only trusted firmware evidence can authorize a unique physical caller-ID screen. */
internal object CoverDisplayPolicy {
    fun <T : Any> select(displays: Iterable<T>, verifiedPhysicalCover: ((T) -> Boolean)?): T? {
        val verify = verifiedPhysicalCover ?: return null
        var match: T? = null
        for (display in displays) {
            if (!verify(display)) continue
            if (match != null) return null
            match = display
        }
        return match
    }
}
