package com.shomer.phone.helpers

import java.io.InputStream
import java.security.MessageDigest

internal object RecordingSafety {
    data class Fingerprint(val bytes: Long, val hash: String)

    fun fingerprint(input: InputStream): Fingerprint {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32_768)
        var size = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            check(count > 0) { "Recording stream stalled" }
            size += count
            digest.update(buffer, 0, count)
        }
        return Fingerprint(size, digest.digest().joinToString("") { "%02x".format(it) })
    }
}

/** Main-thread-only one-use request bound by identity, never by caller number or current primary call. */
internal class RecordingStartGate<T : Any>(private val newToken: () -> String) {
    private data class Request<T>(val token: String, val call: T, val number: String)
    private var pending: Request<T>? = null

    fun issue(call: T, number: String): String? {
        if (pending != null) return null
        return newToken().also { pending = Request(it, call, number) }
    }

    fun take(token: String?, allowed: (T) -> Boolean): Pair<T, String>? {
        val request = pending?.takeIf { it.token == token } ?: return null
        pending = null
        return if (allowed(request.call)) request.call to request.number else null
    }

    fun cancel(token: String) { if (pending?.token == token) pending = null }
    fun invalidateIf(unsafe: (T) -> Boolean) { if (pending?.call?.let(unsafe) == true) pending = null }
    fun clear() { pending = null }
    fun hasPending() = pending != null
}
