package com.shomer.phone.helpers

import android.app.Activity
import com.shomer.phone.activities.DialpadActivity
import com.shomer.phone.activities.MainActivity
import com.shomer.phone.activities.SettingsActivity

/** Main-thread, process-local records only. Never clear another task or any Telecom screen. */
internal object PhoneTaskScreens {
    private val live = mutableListOf<Activity>()

    fun created(activity: Activity) {
        if (activity is MainActivity || activity is DialpadActivity || activity is SettingsActivity) live.add(activity)
    }

    fun destroyed(activity: Activity) {
        live.remove(activity)
    }

    fun previous(activity: Activity): List<Activity> {
        val task = activity.taskId
        if (task < 0) return emptyList()
        return live.filter { it !== activity && it.javaClass == activity.javaClass && it.taskId == task &&
            !it.isFinishing && !it.isDestroyed }
    }

    fun hasLiveMainInTask(activity: Activity): Boolean {
        val task = activity.taskId
        return task >= 0 && live.any { it is MainActivity && it.taskId == task && !it.isDestroyed && !it.isFinishing }
    }

    fun resumed(activity: Activity) {
        if (activity is MainActivity || activity is SettingsActivity) {
            previous(activity).forEach { it.finish() }
        }
    }
}
