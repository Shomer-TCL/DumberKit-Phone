package com.shomer.phone.helpers

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics as Diag
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics.Event

/**
 * Observe only during an actual Phone UI session, not a receiver-created process.
 * One app-context observer survives internal Activity handoffs and is unregistered when Phone goes away.
 * Receiver events remain persisted independently, even when this observer is inactive.
 */
internal object VoicemailDiagnosticSession {
    private const val CLOSE_DEBOUNCE_MS = 750L
    private var installed = false
    private var foreground = false
    private var permissionAtStart = false
    private var observer: VoicemailMwiObserver? = null
    private val resumed = HashSet<Activity>()
    private val handler = Handler(Looper.getMainLooper())

    fun install(app: Application) {
        if (installed) return
        installed = true
        val monitor = VoicemailMwiObserver(app) { /* UI reads the shared, bounded snapshot. */ }
        observer = monitor
        val close = Runnable {
            if (resumed.isEmpty() && foreground) {
                foreground = false
                monitor.stop()
                Diag.endForeground(app)
            }
        }
        fun leave(activity: Activity) {
            if (resumed.remove(activity) && resumed.isEmpty()) {
                handler.removeCallbacks(close)
                handler.postDelayed(close, CLOSE_DEBOUNCE_MS)
            }
        }
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                handler.removeCallbacks(close)
                if (!resumed.add(activity)) return
                val permission = Diag.hasPhonePermission(app)
                if (!foreground) {
                    foreground = true
                    permissionAtStart = permission
                    Diag.beginForeground(app)
                    monitor.start()
                } else if (permission != permissionAtStart) {
                    // Runtime permission changes during an in-app journey are observed, not requested.
                    permissionAtStart = permission
                    monitor.stop()
                    if (permission) monitor.start()
                }
                Diag.record(app, Event.FOREGROUND_ACTIVITY_RESUMED)
            }
            override fun onActivityPaused(activity: Activity) = leave(activity)
            override fun onActivityDestroyed(activity: Activity) = leave(activity)
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) = leave(activity)
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        })
    }

    fun report(): String = "Phone UI session: " + (if (foreground) "open" else "closed") + "\n" +
        (observer?.report() ?: "MWI monitor: unavailable\n")
}
