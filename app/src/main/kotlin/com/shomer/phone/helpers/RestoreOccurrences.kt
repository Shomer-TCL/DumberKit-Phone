package com.shomer.phone.helpers

/** Match existing provider rows one-for-one, without collapsing separate calls in a backup. */
internal class RestoreOccurrences<K>(existing: Iterable<K>) {
    private val remaining = existing.groupingBy { it }.eachCount().toMutableMap()

    fun consume(key: K): Boolean {
        val count = remaining[key] ?: return false
        if (count == 1) remaining.remove(key) else remaining[key] = count - 1
        return true
    }
}
