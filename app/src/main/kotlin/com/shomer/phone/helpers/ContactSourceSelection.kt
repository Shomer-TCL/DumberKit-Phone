package com.shomer.phone.helpers

/** One checkbox state per full source identifier; unrelated hidden sources are never overwritten. */
internal class ContactSourceSelection(sourceIds: Iterable<String>, ignoredAtOpen: Set<String>) {
    private val initialVisibility = sourceIds.associateWith { it !in ignoredAtOpen }
    private val edits = mutableMapOf<String, Boolean>()

    fun isVisible(id: String): Boolean = edits[id] ?: initialVisibility[id] ?: false

    fun toggle(id: String): Boolean {
        val initial = initialVisibility[id] ?: return false
        val next = !isVisible(id)
        if (next == initial) edits.remove(id) else edits[id] = next
        return true
    }

    fun applyTo(currentIgnored: Set<String>): HashSet<String> = HashSet(currentIgnored).apply {
        edits.forEach { (id, visible) ->
            if (visible) remove(id) else add(id)
        }
    }
}
