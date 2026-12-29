package com.shomer.phone.helpers

import android.util.Log
import com.shomer.phone.BuildConfig
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Debug-only event counts, no digits, names, IDs, or personal provider contents. */
internal object PhonePerf {
    private val counters = ConcurrentHashMap<String, AtomicInteger>()
    fun record(event: String) {
        if (!BuildConfig.DEBUG) return
        val count = counters.computeIfAbsent(event) { AtomicInteger() }.incrementAndGet()
        Log.d("PhonePerf", "$event=$count")
    }
}
