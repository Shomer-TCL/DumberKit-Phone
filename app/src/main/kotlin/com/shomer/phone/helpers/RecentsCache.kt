package com.shomer.phone.helpers

import android.content.Context
import org.fossify.commons.helpers.ensureBackgroundThread
import java.io.File

/** Prior versions persisted stale private/blocked caller data before rechecking visibility. */
internal object RecentsCache {
    fun preload(context: Context) {
        val app = context.applicationContext
        ensureBackgroundThread { clear(app) }
    }

    fun clear(context: Context) {
        runCatching { File(context.cacheDir, "dumberkit_recent_calls.json").delete() }
    }
}
