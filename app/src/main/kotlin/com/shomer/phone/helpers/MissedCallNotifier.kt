package com.shomer.phone.helpers

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.ContentValues
import android.provider.CallLog.Calls
import com.shomer.phone.extensions.isOwnDefaultDialer
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.helpers.PERMISSION_READ_CALL_LOG
import org.fossify.commons.helpers.PERMISSION_WRITE_CALL_LOG
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract.PhoneLookup
import org.fossify.commons.extensions.notificationManager
import com.shomer.phone.R
import com.shomer.phone.activities.MissedCallActionActivity
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Telecom gives us the current missed-call summary. Caller lookup can only enrich that exact event. */
class MissedCallNotifier(private val context: Context) {
    companion object {
        const val CHANNEL_ID = "missed_calls"
        const val NOTIFICATION_ID = 43
        internal const val EXTRA_EVENT = "com.shomer.phone.MISSED_NOTICE_EVENT"
        private val policy = MissedNoticePolicy() // main thread only
        private val main = Handler(Looper.getMainLooper())
        private val worker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            ArrayBlockingQueue(1), ThreadPoolExecutor.DiscardOldestPolicy())

        internal fun takeDestination(key: String?): String? {
            if (acknowledgment?.takeIf { it.event.key == key }?.destinationVerified != true) return null
            return policy.takeDestination(key)
        }

        private data class Row(val id: Long, val date: Long, val number: String?, val presentation: Int?)
        private data class Acknowledgment(val event: MissedNoticePolicy.Event, val at: Long, val sourceNumber: String?,
            var rows: List<Row>? = null, var opened: Boolean = false, var destinationVerified: Boolean = false)
        private var acknowledgment: Acknowledgment? = null // main only
        private const val MAX_ACK_ROWS = 200
        private val ackWorker = ThreadPoolExecutor(1, 1, 15L, TimeUnit.SECONDS,
            ArrayBlockingQueue(4), ThreadPoolExecutor.DiscardOldestPolicy()).apply { allowCoreThreadTimeOut(true) }
        private const val UNREAD_MISSED = "type = ? AND new = 1 AND (is_read IS NULL OR is_read = 0)"

        internal fun dismissExact(context: Context, key: String?) {
            if (!policy.dismiss(key)) return
            context.notificationManager.cancel(NOTIFICATION_ID)
            acknowledgment?.takeIf { it.event.key == key }?.let {
                it.opened = true
                finishAcknowledgment(context.applicationContext, it)
            }
        }

        private fun finishAcknowledgment(context: Context, ack: Acknowledgment) {
            val rows = ack.rows ?: return
            if (!ack.opened || acknowledgment !== ack) return
            acknowledgment = null
            if (rows.isEmpty()) return
            ackWorker.execute {
                if (!context.hasPermission(PERMISSION_WRITE_CALL_LOG) ||
                    !runCatching { context.isOwnDefaultDialer() }.getOrDefault(false)) return@execute
                val values = ContentValues().apply { put(Calls.IS_READ, 1); put(Calls.NEW, 0) }
                rows.forEach { row ->
                    val (exact, args) = CallHistoryPolicy.exactSelector(listOf(Calls._ID to row.id.toString(),
                        Calls.DATE to row.date.toString(), Calls.NUMBER to row.number,
                        Calls.NUMBER_PRESENTATION to row.presentation?.toString()))
                    runCatching { context.contentResolver.update(Calls.CONTENT_URI, values, "$UNREAD_MISSED AND ($exact)",
                        arrayOf(Calls.MISSED_TYPE.toString(), *args)) }
                }
            }
        }

        private fun captureRows(context: Context, ack: Acknowledgment): List<Row> {
            if (!context.hasPermission(PERMISSION_READ_CALL_LOG) || ack.event.count !in 1..MAX_ACK_ROWS) return emptyList()
            val uri = Calls.CONTENT_URI.buildUpon().appendQueryParameter(Calls.LIMIT_PARAM_KEY,
                (ack.event.count + 1).toString()).build()
            val columns = arrayOf(Calls._ID, Calls.DATE, Calls.NUMBER, Calls.NUMBER_PRESENTATION)
            return runCatching {
                context.contentResolver.query(uri, columns, "$UNREAD_MISSED AND date <= ?",
                    arrayOf(Calls.MISSED_TYPE.toString(), ack.at.toString()), "${Calls.DATE} DESC, ${Calls._ID} DESC")?.use { c ->
                    val rows = ArrayList<Row>()
                    while (rows.size <= ack.event.count && c.moveToNext()) {
                        rows += Row(c.getLong(0), c.getLong(1), c.getString(2), if (c.isNull(3)) null else c.getInt(3))
                    }
                    val newest = rows.firstOrNull()
                    if (!canAcknowledgeMissedSnapshot(ack.event.count, rows.size, ack.sourceNumber != null,
                            newest?.presentation == Calls.PRESENTATION_ALLOWED &&
                                missedDestination(newest.number) == ack.sourceNumber)) return@use emptyList()
                    rows
                }.orEmpty()
            }.getOrDefault(emptyList())
        }
    }

    /** Called on the main thread in broadcast order. Details are optional. */
    fun show(count: Int, number: String?) {
        val receivedAt = System.currentTimeMillis()
        val source = missedDestination(number)
        val event = policy.receive(count, source)
        acknowledgment = null
        if (event == null) {
            context.notificationManager.cancel(NOTIFICATION_ID)
            return
        }
        // Show the alert immediately, but don't disclose or route a number before the provider confirms its presentation.
        publish(event.copy(number = null), name = null, alert = true)
        val ack = Acknowledgment(event, receivedAt, source)
        acknowledgment = ack
        val app = context.applicationContext
        ackWorker.execute {
            val rows = captureRows(app, ack)
            main.post {
                if (acknowledgment === ack) {
                    ack.rows = rows
                    if (!ack.opened && policy.isCurrent(event) && rows.isNotEmpty()) {
                        val verified = event.number?.takeIf {
                            rows.singleOrNull()?.let { row -> row.presentation == Calls.PRESENTATION_ALLOWED &&
                                missedDestination(row.number) == it } == true
                        }
                        ack.destinationVerified = verified != null
                        val updated = event.copy(count = rows.size, number = verified)
                        // Telecom's cached total can be stale after exact provider updates. Refresh quietly.
                        if (updated.count != event.count || verified != null) publish(updated, name = null, alert = false)
                        if (verified != null) worker.execute {
                            val name = lookupName(verified)
                            main.post {
                                if (name != null && policy.isCurrent(event)) publish(updated, name, alert = false)
                            }
                        }
                    }
                    finishAcknowledgment(app, ack)
                }
            }
        }
    }

    private fun publish(event: MissedNoticePolicy.Event, name: String?, alert: Boolean) {
        val manager = context.notificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.port_missed_calls_channel), NotificationManager.IMPORTANCE_DEFAULT)
        )
        val title = if (event.count == 1) {
            context.getString(R.string.port_missed_call)
        } else {
            context.getString(R.string.port_missed_calls_count, event.count)
        }
        fun base() = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_call_missed_vector)
            .setContentTitle(title)
            .setCategory(Notification.CATEGORY_MISSED_CALL)
            .setOnlyAlertOnce(!alert)
            .setShowWhen(true)
            // A tap or action cannot dismiss a different, newer card. History
            // has its own explicit management of Telecom's missed notification.
            .setAutoCancel(false)
            .setContentIntent(actionIntent(MISSED_CALL_ACTION_OPEN, event.key))
        val builder = base().setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(base().build())
        if (event.count == 1) {
            builder.setContentText(name ?: event.number ?: context.getString(R.string.unknown_caller))
        }
        if (event.number != null) {
            builder.addAction(Notification.Action.Builder(null, context.getString(R.string.port_call_back),
                actionIntent(MISSED_CALL_ACTION_CALL_BACK, event.key)).build())
            builder.addAction(Notification.Action.Builder(null, context.getString(R.string.port_message),
                actionIntent(MISSED_CALL_ACTION_MESSAGE, event.key)).build())
        }
        runCatching { manager.notify(NOTIFICATION_ID, builder.build()) }
    }

    private fun actionIntent(action: String, key: String): PendingIntent {
        val intent = Intent(context, MissedCallActionActivity::class.java).apply {
            this.action = action
            data = Uri.Builder().scheme("shomer-phone").authority("missed")
                .appendPath(action).appendPath(key).build()
            putExtra(EXTRA_EVENT, key)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    private fun lookupName(number: String): String? = runCatching {
        val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        context.contentResolver.query(uri, arrayOf(PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0)?.take(160) else null
        }
    }.getOrNull()
}
