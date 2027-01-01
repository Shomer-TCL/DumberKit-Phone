package com.shomer.phone.vvm

import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Job stop/consent revocation closes the exact current socket, not the default data network. */
internal class MailboxCancel {
    private val cancelled = AtomicBoolean(false)
    private val resource = AtomicReference<Closeable?>(null)
    fun active() = !cancelled.get()
    fun attach(value: Closeable) {
        resource.set(value)
        if (!active()) runCatching { resource.getAndSet(null)?.close() }
    }
    fun detach(value: Closeable) { resource.compareAndSet(value, null) }
    fun cancel() {
        cancelled.set(true)
        runCatching { resource.getAndSet(null)?.close() }
    }
}
