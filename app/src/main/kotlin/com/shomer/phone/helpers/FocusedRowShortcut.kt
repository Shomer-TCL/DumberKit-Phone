package com.shomer.phone.helpers

/** An existing but unstable row is not the same as having no row selected. */
internal sealed interface FocusedRowShortcut<out T> {
    data object NoRow : FocusedRowShortcut<Nothing>
    data object Unavailable : FocusedRowShortcut<Nothing>
    data class Ready<T>(val item: T) : FocusedRowShortcut<T>

    companion object {
        fun <T> resolve(rowFocused: Boolean, ready: Boolean, read: () -> T?): FocusedRowShortcut<T> = when {
            !rowFocused -> NoRow
            !ready -> Unavailable
            else -> read()?.let { Ready(it) } ?: Unavailable
        }
    }
}
