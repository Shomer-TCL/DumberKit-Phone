package org.fossify.phone.helpers

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract.PhoneLookup
import org.fossify.commons.extensions.notificationManager
import org.fossify.phone.R
import org.fossify.phone.activities.MissedCallActionActivity

/** Our own missed-call notification, with Call back and Message for a single missed call. */
class MissedCallNotifier(private val context: Context) {
    companion object {
        const val CHANNEL_ID = "missed_calls"
        const val NOTIFICATION_ID = 43
    }

    fun show(count: Int, number: String?) {
        val manager = context.notificationManager
        if (count <= 0) {
            manager.cancel(NOTIFICATION_ID)
            return
        }

        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.port_missed_calls_channel), NotificationManager.IMPORTANCE_DEFAULT)
        )

        val title = if (count == 1) {
            context.getString(R.string.port_missed_call)
        } else {
            context.getString(R.string.port_missed_calls_count, count)
        }

        val text = when {
            number.isNullOrEmpty() -> context.getString(R.string.unknown_caller)
            else -> lookupName(number) ?: number
        }

        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_call_missed_vector)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(Notification.CATEGORY_MISSED_CALL)
            .setAutoCancel(true)
            .setShowWhen(true)
            .setContentIntent(actionIntent(MISSED_CALL_ACTION_OPEN, null, 10))

        if (count == 1 && !number.isNullOrEmpty()) {
            builder.addAction(Notification.Action.Builder(null, context.getString(R.string.port_call_back), actionIntent(MISSED_CALL_ACTION_CALL_BACK, number, 11)).build())
            builder.addAction(Notification.Action.Builder(null, context.getString(R.string.port_message), actionIntent(MISSED_CALL_ACTION_MESSAGE, number, 12)).build())
        }

        try {
            manager.notify(NOTIFICATION_ID, builder.build())
        } catch (ignored: Exception) {
            // no notification permission: Android 11 has none to ask for, later ones may refuse
        }
    }

    private fun actionIntent(action: String, number: String?, requestCode: Int): PendingIntent {
        val intent = Intent(context, MissedCallActionActivity::class.java).apply {
            this.action = action
            putExtra(EXTRA_MISSED_NUMBER, number)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return PendingIntent.getActivity(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun lookupName(number: String): String? {
        return try {
            val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            context.contentResolver.query(uri, arrayOf(PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        } catch (ignored: Exception) {
            null
        }
    }
}
