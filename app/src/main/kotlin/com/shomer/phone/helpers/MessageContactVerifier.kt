package com.shomer.phone.helpers

import android.os.Handler
import android.os.Looper
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** A blocked provider cannot accumulate queued key actions. Every result is
 * additionally fenced by the Activity's short-lived exact action owner. */
internal object MessageContactVerifier {
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(0, 1, 10L, TimeUnit.SECONDS,
        SynchronousQueue(), ThreadPoolExecutor.AbortPolicy())

    fun verify(check: () -> Boolean, complete: (Boolean) -> Unit) {
        try {
            worker.execute {
                val valid = runCatching(check).getOrDefault(false)
                main.post { complete(valid) }
            }
        } catch (_: RejectedExecutionException) {
            complete(false)
        }
    }
}
