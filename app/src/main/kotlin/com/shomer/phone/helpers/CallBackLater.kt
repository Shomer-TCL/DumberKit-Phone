package com.shomer.phone.helpers

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.fossify.commons.extensions.notificationManager
import com.shomer.phone.R
import com.shomer.phone.activities.CallBackActionActivity
import com.shomer.phone.receivers.CallBackLaterReceiver
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** One number to call back, when, and an optional note. */
data class CallBackEntry(val id: Long, val number: String, val name: String, val dueAt: Long, val note: String)

internal object CallBackIdentity {
    fun path(action: String, id: Long) = action to id.toString()

    fun uri(action: String, id: Long): Uri {
        val (operation, row) = path(action, id)
        return Uri.Builder().scheme("shomer-phone").authority("callback")
            .appendPath(operation).appendPath(row).build()
    }
    fun isDue(dueAt: Long, now: Long): Boolean = dueAt <= now
}

/** Durable reminder list. Alarms and shade actions use the complete saved row identity. */
class CallBackLater(private val context: Context) {
    companion object {
        private const val PREFS = "call_back_later"
        private const val KEY_ENTRIES = "entries"
        private const val NOTIFICATION_ID = 1
        private const val MAX_ENTRIES = 200
        private val lock = Any()
        const val CHANNEL_ID = "call_back_later"
        const val ACTION_DUE = "com.shomer.phone.action.CALL_BACK_DUE"
        const val ACTION_OPEN = "com.shomer.phone.action.CALL_BACK_OPEN"
        const val ACTION_CALL = "com.shomer.phone.action.CALL_BACK_CALL"
        const val ACTION_DONE = "com.shomer.phone.action.CALL_BACK_DONE"
        const val EXTRA_ID = "call_back_id"
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    data class Added(val entry: CallBackEntry, val canAlert: Boolean)

    private fun read(): List<CallBackEntry> {
        val array = JSONArray(prefs.getString(KEY_ENTRIES, "[]"))
        return List(array.length()) {
            val row = array.getJSONObject(it)
            CallBackEntry(row.getLong("id"), row.getString("number"), row.optString("name"),
                row.getLong("dueAt"), row.optString("note"))
        }.sortedBy { it.dueAt }
    }

    fun getEntries(): List<CallBackEntry> = synchronized(lock) { read() }

    fun getEntry(id: Long): CallBackEntry? = runCatching {
        getEntries().firstOrNull { it.id == id }
    }.getOrNull()

    fun add(number: String, name: String, dueAt: Long, note: String): Added = synchronized(lock) {
        val rows = read()
        require(number.isNotBlank() && number.length <= 128 && rows.size < MAX_ENTRIES)
        val id = generateSequence { UUID.randomUUID().mostSignificantBits ushr 1 }
            .first { it != 0L && rows.none { row -> row.id == it } }
        val entry = CallBackEntry(id, number, name.take(180), dueAt, note.take(500))
        save(rows + entry)
        channel()
        val scheduled = runCatching { schedule(entry); true }.getOrDefault(false)
        Added(entry, scheduled && canPost())
    }

    fun remove(id: Long): Boolean = synchronized(lock) {
        runCatching {
            val rows = read()
            if (rows.none { it.id == id }) return false
            save(rows.filter { it.id != id })
            alarmManager().cancel(alarmIntent(id))
            context.notificationManager.cancel(tag(id), NOTIFICATION_ID)
            true
        }.getOrDefault(false)
    }

    /** Re-arm lost alarms, preserving saved reminders even if a surface is blocked. */
    fun rescheduleAll() {
        val entries = runCatching { getEntries() }.getOrDefault(emptyList())
        entries.forEach { entry -> runCatching { schedule(entry) } }
    }

    private fun channel() {
        context.notificationManager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.port_call_back_later),
                NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun canPost(): Boolean = context.notificationManager.areNotificationsEnabled() &&
        context.notificationManager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE

    fun showDue(id: Long) = synchronized(lock) {
        val entry = getEntry(id) ?: return@synchronized
        if (!CallBackIdentity.isDue(entry.dueAt, System.currentTimeMillis())) return@synchronized
        channel()
        if (!canPost()) return@synchronized
        val who = entry.name.ifEmpty { entry.number }
        val publicVersion = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_phone_vector)
            .setContentTitle(context.getString(R.string.port_call_back_later)).build()
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_phone_vector)
            .setContentTitle(context.getString(R.string.port_call_back_who, who))
            .setContentText(entry.note.ifEmpty { entry.number })
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setShowWhen(true)
            .setContentIntent(actionIntent(ACTION_OPEN, entry.id))
            .addAction(Notification.Action.Builder(null, context.getString(R.string.port_call_now), actionIntent(ACTION_CALL, entry.id)).build())
            .addAction(Notification.Action.Builder(null, context.getString(R.string.port_done), actionIntent(ACTION_DONE, entry.id)).build())
            .build()
        runCatching { context.notificationManager.notify(tag(entry.id), NOTIFICATION_ID, notification) }
        Unit
    }

    private fun schedule(entry: CallBackEntry) {
        if (CallBackIdentity.isDue(entry.dueAt, System.currentTimeMillis())) {
            showDue(entry.id)
        } else {
            alarmManager().setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, entry.dueAt, alarmIntent(entry.id))
        }
    }

    private fun save(entries: List<CallBackEntry>) {
        val array = JSONArray()
        entries.forEach {
            array.put(JSONObject().put("id", it.id).put("number", it.number).put("name", it.name)
                .put("dueAt", it.dueAt).put("note", it.note))
        }
        val old = prefs.getString(KEY_ENTRIES, null)
        if (!prefs.edit().putString(KEY_ENTRIES, array.toString()).commit()) {
            prefs.edit().putString(KEY_ENTRIES, old).commit()
            error("Reminder could not be saved")
        }
    }

    private fun alarmManager() = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private fun tag(id: Long) = "callback:$id"

    private fun alarmIntent(id: Long): PendingIntent {
        val intent = Intent(context, CallBackLaterReceiver::class.java).apply {
            action = ACTION_DUE
            data = CallBackIdentity.uri(ACTION_DUE, id)
            putExtra(EXTRA_ID, id)
        }
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    private fun actionIntent(action: String, id: Long): PendingIntent {
        val intent = Intent(context, CallBackActionActivity::class.java).apply {
            this.action = action
            data = CallBackIdentity.uri(action, id)
            putExtra(EXTRA_ID, id)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }
}
