package com.shomer.phone.helpers

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.ContentValues
import android.provider.CallLog.Calls
import com.shomer.phone.extensions.clearMissedCalls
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
import com.shomer.phone.receivers.MissedCallDismissReceiver
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The missed-call card. Telecom's broadcast says that there is something to show; the call log's own unread rows
 * say what. Telecom rereads exactly those rows (missed, new, unread) at every start of the phone, so a dismissed or
 * seen call must be marked there, or it comes back after a restart.
 *
 * Every card carries what it covers ([MissedCover]) in its own intents, so dismissing it works after this process
 * has died, and never marks a call that came in later.
 */
class MissedCallNotifier(context: Context) {
    companion object {
        const val CHANNEL_ID = "missed_calls"
        const val NOTIFICATION_ID = 43
        internal const val EXTRA_EVENT = "com.shomer.phone.MISSED_NOTICE_EVENT"
        private const val EXTRA_NEWEST_ID = "com.shomer.phone.MISSED_NOTICE_NEWEST_ID"
        private const val EXTRA_SHOWN_AT = "com.shomer.phone.MISSED_NOTICE_SHOWN_AT"
        private const val DONE_LIMIT_MS = 8_000L // a broadcast has 10 seconds
        private val policy = MissedNoticePolicy() // main thread only
        private var ownClears = 0 // main thread only
        private val main = Handler(Looper.getMainLooper())

        /** Reads and marks in order; nothing is ever dropped. */
        private val worker = ThreadPoolExecutor(1, 1, 15L, TimeUnit.SECONDS, LinkedBlockingQueue())
            .apply { allowCoreThreadTimeOut(true) }

        // The same card is published again once its rows are read: its intents then carry the exact cover.
        private const val CARD_INTENT_FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        internal fun coverOf(intent: Intent) =
            MissedCover(intent.getLongExtra(EXTRA_NEWEST_ID, 0), intent.getLongExtra(EXTRA_SHOWN_AT, 0))

        internal fun takeDestination(key: String?): String? = policy.takeDestination(key)
    }

    private val context = context.applicationContext

    /** Called on the main thread in broadcast order. [done] is called once, when the card is complete. */
    fun show(count: Int, number: String?, done: () -> Unit = {}) {
        val finish = finishOnce(done)
        val event = policy.receive(count)
        if (event == null) {
            // Telecom answers our own clearing with a zero, which may overtake a call missed at that very moment.
            if (ownClears > 0) {
                ownClears--
                showWhatIsLeft(finish)
            } else {
                context.notificationManager.cancel(NOTIFICATION_ID)
                finish()
            }
            return
        }

        // Show the alert immediately, but don't disclose or route a number before the provider confirms its presentation.
        publish(event, MissedCover(0, System.currentTimeMillis()), name = null, alert = true)
        val reported = missedDestination(number)
        worker.execute {
            val unread = readUnread()
            main.post {
                if (unread.isNullOrEmpty()) finish() else {
                    val card = missedCard(count, reported, unread)
                    val refined = policy.refine(event.key, card.count, card.number)
                    if (refined == null) finish() else publishQuietly(refined, unread, finish)
                }
            }
        }
    }

    /** The user dismissed or opened the card with this [key]: the calls it covers are seen. Main thread. */
    internal fun acknowledge(key: String?, cover: MissedCover, done: () -> Unit = {}) {
        val finish = finishOnce(done)
        // An older card's intent must not take away a newer card.
        if (policy.dismiss(key) || policy.currentKey == null) context.notificationManager.cancel(NOTIFICATION_ID)
        settle(cover, finish) { _, _ -> true }
    }

    /** The user looked at the call history, whose newest call has this row ID. Main thread. */
    internal fun historySeen(newestId: Long) {
        if (newestId <= 0) return
        settle(MissedCover(newestId, 0), {}) { marked, newer ->
            marked > 0 || (newer.isEmpty() && isCardShown())
        }
    }

    /** Marks what [cover] covers, then makes the card and Telecom's count match what is still unseen. */
    private fun settle(cover: MissedCover, finish: () -> Unit, needed: (Int, List<MissedRow>) -> Boolean) {
        val key = policy.currentKey
        worker.execute {
            val marked = markSeen(cover)
            val unread = readUnread()
            val newer = unread.orEmpty().filter { cover.newestId in 1 until it.id }
            main.post {
                // A card that came in meanwhile reads the call log after this marking and is right by itself.
                if (unread != null && policy.currentKey == key && needed(marked, newer)) {
                    if (newer.isNotEmpty()) {
                        showUnread(newer, finish)
                        return@post
                    }
                    policy.receive(0)
                    context.notificationManager.cancel(NOTIFICATION_ID)
                    if (unread.isEmpty()) clearTelecomCount()
                }
                finish()
            }
        }
    }

    private fun showWhatIsLeft(finish: () -> Unit) {
        val key = policy.currentKey
        worker.execute {
            val unread = readUnread()
            main.post {
                if (policy.currentKey != key) finish()
                else if (!unread.isNullOrEmpty()) showUnread(unread, finish)
                else {
                    context.notificationManager.cancel(NOTIFICATION_ID)
                    finish()
                }
            }
        }
    }

    /** These calls have alerted already. */
    private fun showUnread(unread: List<MissedRow>, finish: () -> Unit) {
        val event = checkNotNull(policy.receive(unread.size))
        publishQuietly(checkNotNull(policy.refine(event.key, unread.size, unread.singleOrNull()?.destination)), unread, finish)
    }

    private fun publishQuietly(event: MissedNoticePolicy.Event, unread: List<MissedRow>, finish: () -> Unit) {
        val cover = MissedCover(unread.maxOf { it.id }, System.currentTimeMillis())
        publish(event, cover, name = null, alert = false)
        val number = event.number ?: return finish()
        worker.execute {
            val name = lookupName(number)
            main.post {
                if (name != null && policy.isCurrent(event)) publish(event, cover, name, alert = false)
                finish()
            }
        }
    }

    /** So the next missed call counts from one, and nothing old is shown again. */
    private fun clearTelecomCount() {
        ownClears++
        worker.execute {
            if (!context.clearMissedCalls()) main.post { if (ownClears > 0) ownClears-- }
        }
    }

    private fun isCardShown() = runCatching {
        context.notificationManager.activeNotifications.any { it.id == NOTIFICATION_ID }
    }.getOrDefault(false)

    private fun markSeen(cover: MissedCover): Int {
        if (!context.hasPermission(PERMISSION_WRITE_CALL_LOG) ||
            !runCatching { context.isOwnDefaultDialer() }.getOrDefault(false)) return 0
        val values = ContentValues().apply { put(Calls.IS_READ, 1); put(Calls.NEW, 0) }
        val (selection, args) = cover.selection()
        return runCatching { context.contentResolver.update(Calls.CONTENT_URI, values, selection, args) }.getOrDefault(0)
    }

    /** The rows Telecom would show again at the next start; null when the call log can't be read. */
    private fun readUnread(): List<MissedRow>? {
        if (!context.hasPermission(PERMISSION_READ_CALL_LOG)) return null
        return runCatching {
            context.contentResolver.query(Calls.CONTENT_URI, arrayOf(Calls._ID, Calls.NUMBER, Calls.NUMBER_PRESENTATION),
                "${Calls.TYPE} = ? AND ${Calls.NEW} = 1 AND ${Calls.IS_READ} = 0",
                arrayOf(Calls.MISSED_TYPE.toString()), null)?.use { c ->
                val rows = ArrayList<MissedRow>()
                while (c.moveToNext()) {
                    val allowed = !c.isNull(2) && c.getInt(2) == Calls.PRESENTATION_ALLOWED
                    rows += MissedRow(c.getLong(0), if (allowed) missedDestination(c.getString(1)) else null)
                }
                rows
            }
        }.getOrNull()
    }

    private fun finishOnce(done: () -> Unit): () -> Unit {
        var finished = false
        val once = { if (!finished) { finished = true; done() } }
        main.postDelayed(once, DONE_LIMIT_MS)
        return once
    }

    private fun publish(event: MissedNoticePolicy.Event, cover: MissedCover, name: String?, alert: Boolean) {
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
            // A tap or action cannot dismiss a different, newer card.
            .setAutoCancel(false)
            .setContentIntent(actionIntent(MISSED_CALL_ACTION_OPEN, event.key, cover))
            // Sent only when the user removes the card, not when the app replaces or cancels it.
            .setDeleteIntent(dismissIntent(event.key, cover))
        val builder = base().setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(base().build())
        if (event.count == 1) {
            builder.setContentText(name ?: event.number ?: context.getString(R.string.unknown_caller))
        }
        if (event.number != null) {
            builder.addAction(Notification.Action.Builder(null, context.getString(R.string.port_call_back),
                actionIntent(MISSED_CALL_ACTION_CALL_BACK, event.key, cover)).build())
            builder.addAction(Notification.Action.Builder(null, context.getString(R.string.port_message),
                actionIntent(MISSED_CALL_ACTION_MESSAGE, event.key, cover)).build())
        }
        runCatching { manager.notify(NOTIFICATION_ID, builder.build()) }
    }

    private fun actionIntent(action: String, key: String, cover: MissedCover): PendingIntent {
        val intent = cardIntent(MissedCallActionActivity::class.java, action, key, cover)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(context, 0, intent, CARD_INTENT_FLAGS)
    }

    private fun dismissIntent(key: String, cover: MissedCover): PendingIntent {
        val intent = cardIntent(MissedCallDismissReceiver::class.java, MISSED_CALL_ACTION_DISMISS, key, cover)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        return PendingIntent.getBroadcast(context, 0, intent, CARD_INTENT_FLAGS)
    }

    private fun cardIntent(target: Class<*>, action: String, key: String, cover: MissedCover) =
        Intent(context, target).apply {
            this.action = action
            data = Uri.Builder().scheme("shomer-phone").authority("missed")
                .appendPath(action).appendPath(key).build()
            putExtra(EXTRA_EVENT, key)
            putExtra(EXTRA_NEWEST_ID, cover.newestId)
            putExtra(EXTRA_SHOWN_AT, cover.shownAt)
        }

    private fun lookupName(number: String): String? = runCatching {
        val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        context.contentResolver.query(uri, arrayOf(PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0)?.take(160) else null
        }
    }.getOrNull()
}
