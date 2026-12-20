package com.shomer.phone.helpers

/** A file-list result belongs only to the exact still-open loading window that requested it. */
internal class ImportLookupOwner<T : Any> {
    private var pending: T? = null

    fun replace(next: T): T? = pending.also { pending = next }

    fun cancel(): T? = pending.also { pending = null }

    fun dismiss(owner: T) {
        if (pending === owner) cancel()
    }

    fun consume(owner: T, visible: Boolean, active: Boolean): Boolean {
        if (pending !== owner) return false
        cancel()
        return visible && active
    }
}
