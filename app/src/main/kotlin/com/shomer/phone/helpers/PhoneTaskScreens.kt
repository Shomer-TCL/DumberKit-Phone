package com.shomer.phone.helpers

import android.app.Activity
import com.shomer.phone.activities.DialpadActivity
import com.shomer.phone.activities.MainActivity
import com.shomer.phone.activities.SettingsActivity

/** Main-thread, process-local ordinary Phone screens. Retire only our own duplicate activities;
 * never finish an external caller task, Settings from another app, or any Telecom screen. */
internal object PhoneTaskScreens {
    private val live = mutableListOf<Activity>()

    fun created(activity: Activity) {
        if (activity is MainActivity || activity is DialpadActivity || activity is SettingsActivity) live.add(activity)
    }

    fun destroyed(activity: Activity) {
        live.remove(activity)
    }

    fun previous(activity: Activity): List<Activity> {
        return live.filter { it !== activity && it.javaClass == activity.javaClass &&
            !it.isFinishing && !it.isDestroyed }
    }

    fun resumed(activity: Activity) {
        if (activity is MainActivity || activity is SettingsActivity) {
            previous(activity).forEach { it.finish() }
        }
    }
}
