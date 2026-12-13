package com.shomer.phone.helpers

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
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

        internal fun takeDestination(key: String?): String? = policy.takeDestination(key)

        internal fun dismissExact(context: Context, key: String?) {
            if (policy.dismiss(key)) context.notificationManager.cancel(NOTIFICATION_ID)
        }
    }

    /** Called on the main thread in broadcast order. Details are optional. */
    fun show(count: Int, number: String?) {
        val event = policy.receive(count, destination(number))
        if (event == null) {
            context.notificationManager.cancel(NOTIFICATION_ID)
            return
        }
        publish(event, name = null, alert = true)
        if (event.number != null) worker.execute {
            val name = lookupName(event.number)
            main.post {
                if (name != null && policy.isCurrent(event)) publish(event, name, alert = false)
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

    /** No unexpected service codes, post-dial tokens or unintended address schemes in actions. */
    private fun destination(number: String?): String? {
        val source = number?.takeIf { it.length in 1..64 } ?: return null
        if (source.any { it !in "0123456789+-(). " }) return null
        val compact = source.filter { it == '+' || it in '0'..'9' }
        return compact.takeIf { it.matches(Regex("\\+?[0-9]{1,32}")) }
    }

    private fun lookupName(number: String): String? = runCatching {
        val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        context.contentResolver.query(uri, arrayOf(PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0)?.take(160) else null
        }
    }.getOrNull()
}
