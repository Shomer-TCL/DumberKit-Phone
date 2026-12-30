package com.shomer.phone.helpers

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.shomer.phone.activities.MainActivity
import com.shomer.phone.activities.DialpadActivity
import com.shomer.phone.activities.DialEntryActivity
import com.shomer.phone.activities.SplashActivity

/**
 * Knows when the whole app went to the background (no screen of it showing), so the main screen can go back to the
 * call history when the user comes back, but not when they only come back from one of the app's own screens.
 */
object AppForeground {
    private var installed = false
    private var started = 0

    /** Set when the last visible screen of the app stopped; cleared by [consumeWasInBackground]. */
    private var wasInBackground = false

    fun install(app: Application) {
        if (installed) return
        installed = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                started++
                if (started == 1 || activity is MainActivity || activity is DialpadActivity ||
                    activity is DialEntryActivity || activity is SplashActivity) {
                    PhoneContactsIndex.appStarted(app, activity is MainActivity || activity is DialpadActivity ||
                        activity is DialEntryActivity || activity is SplashActivity)
                }
            }

            override fun onActivityStopped(activity: Activity) {
                started = (started - 1).coerceAtLeast(0)
                if (started == 0 && !activity.isChangingConfigurations) {
                    wasInBackground = true
                    PhoneContactsIndex.appStopped(app)
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity is MainActivity || activity is DialpadActivity || activity is DialEntryActivity) {
                    PhoneContactsIndex.appStarted(app, prewarm = true)
                }
            }
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    fun consumeWasInBackground(): Boolean {
        val was = wasInBackground
        wasInBackground = false
        return was
    }
}
