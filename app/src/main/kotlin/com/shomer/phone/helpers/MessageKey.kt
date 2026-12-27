package com.shomer.phone.helpers

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.core.content.ContextCompat

/** A screen where the call button calls a number: the Messages key writes to that same number. */
interface MessageKeyTarget {
    /** False when there is no number here, so the key opens the conversation list as everywhere else. */
    fun onMessageKey(): Boolean
}

/**
 * The phone's Messages key never reaches an app: Android starts Shomer Messages, which then asks the app in front
 * whether it opens the message itself (MessageKeyActivity there). Only Messages holds the permission to ask.
 */
object MessageKey {
    // The same names as in Shomer Messages.
    private const val ACTION = "com.shomer.messages.action.MESSAGE_KEY"
    private const val PERMISSION = "com.shomer.messages.permission.MESSAGE_KEY"
    private const val EXTRA_DEADLINE = "deadline"

    // The question comes just after this screen is paused for it; a first start of Messages takes a moment.
    private const val JUST_LEFT_MS = 5000L

    private var screen: Activity? = null
    private var pausedAt = 0L

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!isOrderedBroadcast || resultCode == Activity.RESULT_OK) return
            val now = SystemClock.uptimeMillis()
            val activity = screen ?: return
            if (now > intent.getLongExtra(EXTRA_DEADLINE, 0L)) return
            if (pausedAt != 0L && now - pausedAt > JUST_LEFT_MS) return
            if (activity.isFinishing || activity.isDestroyed || popupOpen()) return
            if ((activity as? MessageKeyTarget)?.onMessageKey() == true) resultCode = Activity.RESULT_OK
        }
    }

    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                if (screen == null) {
                    ContextCompat.registerReceiver(app, receiver, IntentFilter(ACTION), PERMISSION, null,
                        ContextCompat.RECEIVER_EXPORTED)
                }
                screen = activity
                pausedAt = 0L
            }

            override fun onActivityPaused(activity: Activity) {
                if (screen === activity) pausedAt = SystemClock.uptimeMillis()
            }

            override fun onActivityStopped(activity: Activity) {
                if (screen !== activity) return
                screen = null
                app.unregisterReceiver(receiver)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /** A dialog or menu over the screen has the keys, so the row behind it is not what is being looked at. */
    private fun popupOpen(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
        WindowInspector.getGlobalWindowViews().any { view ->
            val window = view.layoutParams as? WindowManager.LayoutParams
            window != null && view.windowVisibility == View.VISIBLE && view.isShown &&
                window.type != WindowManager.LayoutParams.TYPE_BASE_APPLICATION &&
                window.type <= WindowManager.LayoutParams.LAST_SUB_WINDOW &&
                window.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE == 0
        }
}
