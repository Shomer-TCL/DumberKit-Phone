package org.fossify.phone.helpers

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.fossify.commons.extensions.notificationManager
import org.fossify.phone.R
import org.fossify.phone.activities.CallBackActionActivity
import org.fossify.phone.receivers.CallBackLaterReceiver
import org.json.JSONArray
import org.json.JSONObject

/** One number to call back, when, and an optional note. */
data class CallBackEntry(val id: Long, val number: String, val name: String, val dueAt: Long, val note: String)

/** The "call back later" list: kept in its own small store, with an alarm and a notification for each entry. */
class CallBackLater(private val context: Context) {
    companion object {
        private const val PREFS = "call_back_later"
        private const val KEY_ENTRIES = "entries"
        const val CHANNEL_ID = "call_back_later"
        const val ACTION_DUE = "org.fossify.phone.action.CALL_BACK_DUE"
        const val ACTION_CALL = "org.fossify.phone.action.CALL_BACK_CALL"
        const val ACTION_DONE = "org.fossify.phone.action.CALL_BACK_DONE"
        const val EXTRA_ID = "call_back_id"

        // notification ids start here, one per entry
        private const val NOTIFICATION_BASE = 5000
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getEntries(): List<CallBackEntry> {
        val result = ArrayList<CallBackEntry>()
        try {
            val array = JSONArray(prefs.getString(KEY_ENTRIES, "[]"))
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                result.add(CallBackEntry(o.getLong("id"), o.getString("number"), o.optString("name"), o.getLong("dueAt"), o.optString("note")))
            }
        } catch (ignored: Exception) {
        }
        return result.sortedBy { it.dueAt }
    }

    fun getEntry(id: Long) = getEntries().firstOrNull { it.id == id }

    fun add(number: String, name: String, dueAt: Long, note: String): CallBackEntry {
        val entry = CallBackEntry(System.currentTimeMillis(), number, name, dueAt, note)
        save(getEntries() + entry)
        schedule(entry)
        return entry
    }

    fun remove(id: Long) {
        save(getEntries().filter { it.id != id })
        alarmManager().cancel(alarmIntent(id))
        context.notificationManager.cancel(notificationId(id))
    }

    /** Alarms are lost when the phone restarts; this sets them all again. */
    fun rescheduleAll() {
        getEntries().forEach { schedule(it) }
    }

    fun showDue(id: Long) {
        val entry = getEntry(id) ?: return
        val manager = context.notificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.port_call_back_later), NotificationManager.IMPORTANCE_HIGH)
        )

        val who = entry.name.ifEmpty { entry.number }
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_phone_vector)
            .setContentTitle(context.getString(R.string.port_call_back_who, who))
            .setContentText(entry.note.ifEmpty { entry.number })
            .setCategory(Notification.CATEGORY_REMINDER)
            .setShowWhen(true)
            .setContentIntent(actionIntent(ACTION_CALL, entry.id))
            .addAction(Notification.Action.Builder(null, context.getString(R.string.port_call_now), actionIntent(ACTION_CALL, entry.id)).build())
            .addAction(Notification.Action.Builder(null, context.getString(R.string.port_done), actionIntent(ACTION_DONE, entry.id)).build())
            .build()

        try {
            manager.notify(notificationId(entry.id), notification)
        } catch (ignored: Exception) {
        }
    }

    private fun schedule(entry: CallBackEntry) {
        if (entry.dueAt <= System.currentTimeMillis()) {
            showDue(entry.id)
            return
        }
        alarmManager().setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, entry.dueAt, alarmIntent(entry.id))
    }

    private fun save(entries: List<CallBackEntry>) {
        val array = JSONArray()
        entries.forEach {
            array.put(JSONObject().put("id", it.id).put("number", it.number).put("name", it.name).put("dueAt", it.dueAt).put("note", it.note))
        }
        prefs.edit().putString(KEY_ENTRIES, array.toString()).apply()
    }

    private fun alarmManager() = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    private fun notificationId(id: Long) = NOTIFICATION_BASE + (id % 100000).toInt()

    private fun alarmIntent(id: Long): PendingIntent {
        val intent = Intent(context, CallBackLaterReceiver::class.java).apply {
            action = ACTION_DUE
            putExtra(EXTRA_ID, id)
        }
        return PendingIntent.getBroadcast(context, notificationId(id), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun actionIntent(action: String, id: Long): PendingIntent {
        val intent = Intent(context, CallBackActionActivity::class.java).apply {
            this.action = action
            putExtra(EXTRA_ID, id)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val requestCode = notificationId(id) * 2 + if (action == ACTION_CALL) 0 else 1
        return PendingIntent.getActivity(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}
