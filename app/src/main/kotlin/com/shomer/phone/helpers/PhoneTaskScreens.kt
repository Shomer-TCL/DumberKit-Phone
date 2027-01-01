package com.shomer.phone.helpers

import android.app.Activity
import android.os.Bundle
import java.util.UUID
import com.shomer.phone.activities.DialpadActivity
import com.shomer.phone.activities.MainActivity
import com.shomer.phone.activities.SettingsActivity
import com.shomer.phone.activities.ManageSpeedDialActivity
import com.shomer.phone.activities.VoicemailDiagnosticsActivity

/**
 * Only Phone-owned navigational surfaces, not tasks. A fresh intentional entry discards
 * abandoned submenus from that task, rather than reordering them under the new surface.
 * Ordinary Back/resume and configuration recreation are not new entries.
 */
internal object PhoneTaskScreens {
    private val live = mutableListOf<Activity>()
    private val entryEpochs = mutableMapOf<Activity, String>()
    private const val STATE_EPOCH = "phone.navigation.epoch"

    /** Android can retain stopped Activity records across process death. Persist a bounded
     * per-task generation only for navigation (never user content). A restored submenu
     * from an abandoned entry must not appear beneath a fresh primary entry. */
    private fun prefs(a: Activity) = a.getSharedPreferences("phone_navigation", Activity.MODE_PRIVATE)
    private fun key(a: Activity) = "task." + a.taskId
    private fun epoch(a: Activity): String? = prefs(a).getString(key(a), null)
    private fun newEntry(a: Activity) {
        val p = prefs(a)
        val old = p.all.keys.filter { it.startsWith("task.") && it != key(a) }.sorted()
        val edit = p.edit()
        old.take((old.size - 47).coerceAtLeast(0)).forEach { edit.remove(it) }
        val next = UUID.randomUUID().toString()
        edit.putString(key(a), next).apply()
        entryEpochs[a] = next
    }

    private fun auxiliary(a: Activity) = a is SettingsActivity || a is ManageSpeedDialActivity ||
        a is VoicemailDiagnosticsActivity ||
        a.javaClass.name in setOf("org.fossify.commons.activities.CustomizationActivity",
            "org.fossify.commons.activities.ManageBlockedNumbersActivity")

    fun created(activity: Activity, savedState: Bundle?) {
        if (activity is MainActivity || activity is DialpadActivity || auxiliary(activity)) live.add(activity)
        if (auxiliary(activity) || activity is DialpadActivity) {
            val saved = savedState?.getString(STATE_EPOCH)
            val current = epoch(activity)
            (saved ?: current)?.let { entryEpochs[activity] = it }
            if (saved != null && current != null && saved != current) {
                if (activity is DialpadActivity) activity.retireAbandonedKeypad() else activity.finish()
            }
        }
    }

    fun saving(activity: Activity, out: Bundle) {
        if (auxiliary(activity) || activity is DialpadActivity) {
            entryEpochs[activity]?.let { out.putString(STATE_EPOCH, it) }
        }
    }

    fun destroyed(activity: Activity) { live.remove(activity); entryEpochs.remove(activity) }

    private fun other(activity: Activity): List<Activity> = live.filter {
        it !== activity && !it.isFinishing && !it.isDestroyed
    }

    fun previous(activity: Activity): List<Activity> = other(activity).filter { it.javaClass == activity.javaClass }

    fun resumed(activity: Activity) {
        if (activity is MainActivity || auxiliary(activity)) {
            // Same-class obsolete copies only. Never close a whole external caller task.
            previous(activity).asReversed().forEach { it.finish() }
        }
    }

    /** User entered a fresh root or keypad, not returning from a child or a call. */
    fun primaryEntered(activity: Activity, retireKeypads: Boolean) {
        newEntry(activity)
        for (old in other(activity).asReversed()) {
            if (old.taskId == activity.taskId && auxiliary(old)) old.finish()
            if (retireKeypads && old is DialpadActivity) old.retireAbandonedKeypad()
        }
    }

    fun settingsEntered(activity: Activity) {
        // A direct Settings re-entry replaces its old submenu, but an ordinary
        // Settings visit from a keypad must preserve that keypad for Back.
        for (old in other(activity).asReversed()) {
            if (old.taskId == activity.taskId && auxiliary(old) && old !is SettingsActivity) old.finish()
        }
    }
}
