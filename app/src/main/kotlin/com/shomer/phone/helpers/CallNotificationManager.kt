package com.shomer.phone.helpers

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import android.widget.RemoteViews
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.fossify.commons.extensions.notificationManager
import org.fossify.commons.extensions.setText
import org.fossify.commons.extensions.setVisibleIf
import com.shomer.phone.R
import com.shomer.phone.activities.CallActivity
import com.shomer.phone.extensions.getStateCompat
import com.shomer.phone.extensions.config
import com.shomer.phone.models.CallContact
import com.shomer.phone.receivers.CallActionReceiver

class CallNotificationManager(private val context: Context) {
    companion object {
        private const val CALL_NOTIFICATION_ID = 42
        private const val CALL_TAG_PREFIX = "shomer-call-"
        const val ONGOING_CHANNEL = "simple_dialer_call"
        const val INCOMING_CHANNEL = "simple_dialer_call_high_priority"
        private val thumbnailWorker = ThreadPoolExecutor(1, 1, 15L, TimeUnit.SECONDS,
            ArrayBlockingQueue(1), ThreadPoolExecutor.DiscardOldestPolicy()).apply { allowCoreThreadTimeOut(true) }
    }

    private val notificationManager = context.notificationManager
    private val callContactAvatarHelper = CallContactAvatarHelper(context)
    private val main = Handler(Looper.getMainLooper())
    private val policy = CallNotificationPolicy()
    private data class Surface(
        val call: Call, val state: Int, val channel: String, val identity: CallCallerFingerprint, val showAnswer: Boolean,
        val allowCover: Boolean
    )
    private var visible: Surface? = null
    private var visibleTag: String? = null

    /** Never wait on the contacts provider before putting call controls on screen. */
    fun setupNotification(lowPriority: Boolean = false) {
        val call = CallManager.getPrimaryCall()
        val state = call.getStateCompat()
        when (CallNotificationPolicy.refresh(state, CallManager.hasLiveCallForNotification())) {
            CallNotificationPolicy.Refresh.CLEAR -> {
                cancelNotification()
                return
            }
            CallNotificationPolicy.Refresh.KEEP -> {
                retireStaleRingingCard(call, state)
                return
            }
            CallNotificationPolicy.Refresh.UPDATE -> Unit
        }
        if (call == null) {
            retireStaleRingingCard(null, state)
            return
        }
        val ringing = state == Call.STATE_RINGING
        val preferred = if (ringing && !lowPriority) INCOMING_CHANNEL else ONGOING_CHANNEL
        val alternate = if (preferred == INCOMING_CHANNEL) ONGOING_CHANNEL else INCOMING_CHANNEL
        val channel = when {
            isReadable(preferred) -> preferred
            ringing && isReadable(alternate) -> alternate
            else -> {
                retireStaleRingingCard(call, state, channelAvailable = false)
                return
            }
        }
        val surface = Surface(call, state, channel, CallCallerFingerprint.capture(call),
            ringing && CallManager.canAnswerWithoutEnding(call), ringing && context.config.outerScreenCaller)
        val previous = visible
        if (surface == previous) return
        val request = policy.beginRefresh()
        val freshRinging = ringing && (previous?.call !== call || previous.state != state)
        val tag = visibleTag?.takeIf { previous?.call === call } ?: CALL_TAG_PREFIX + java.util.UUID.randomUUID()
        val fsi = ringing && !lowPriority && channel == INCOMING_CHANNEL && canShowFullScreen()
        // Publish the new call under a new Android key before retiring the
        // earlier one. Waiting is a new incoming alert, not an ongoing update.
        if (!publishNotification(null, null, surface, tag, fullscreen = fsi, alert = freshRinging)) {
            retireStaleRingingCard(call, state, identityUnchanged =
                previous?.identity == surface.identity && previous?.allowCover == surface.allowCover)
            return
        }
        if (tag != visibleTag) {
            visibleTag?.let { notificationManager.cancel(it, CALL_NOTIFICATION_ID) }
            notificationManager.cancel(CALL_NOTIFICATION_ID) // legacy untagged card, if present
            cancelOtherCallCards(keep = tag)
        }
        visibleTag = tag
        visible = surface
        runCatching {
            getCallContact(context.applicationContext, call) { contact ->
                fun isStillCurrent(): Boolean {
                    val current = CallManager.getPrimaryCall()
                    return policy.shouldPublish(request, call, state, current, current.getStateCompat())
                }
                main.post {
                    if (isStillCurrent()) {
                        // Keep the same key and FSI token: a fast enrichment
                        // cannot remove a still-pending original FSI request.
                        publishNotification(contact, null, surface, tag, fullscreen = fsi, alert = false)
                        // The caller lookup reports on main. A photo provider must
                        // not block call keys and older Android lacks bounded thumbnails.
                        if (Build.VERSION.SDK_INT >= 29 && contact.photoUri.isNotEmpty()) {
                            thumbnailWorker.execute {
                                val avatar = callContactAvatarHelper.getCallContactAvatar(contact) ?: return@execute
                                main.post {
                                    if (isStillCurrent()) publishNotification(contact, avatar, surface, tag,
                                        fullscreen = fsi, alert = false)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun retireStaleRingingCard(
        call: Call?, state: Int, identityUnchanged: Boolean = true, channelAvailable: Boolean = true
    ) {
        val old = visible ?: return
        if (CoverCallNotification.shouldRetire(
                old.call, old.state, call, state, identityUnchanged, channelAvailable
            )) {
            cancelNotification()
        }
    }

    private fun isReadable(channelId: String): Boolean {
        ensureChannel(channelId)
        if (!notificationManager.areNotificationsEnabled()) return false
        val channel = notificationManager.getNotificationChannel(channelId) ?: return false
        if (channel.importance == NotificationManager.IMPORTANCE_NONE) return false
        return Build.VERSION.SDK_INT < 28 || channel.group?.let {
            notificationManager.getNotificationChannelGroup(it)?.isBlocked
        } != true
    }

    fun canShowFullScreen(): Boolean = isReadable(INCOMING_CHANNEL) &&
        (notificationManager.getNotificationChannel(INCOMING_CHANNEL)?.importance ?: 0) >= NotificationManager.IMPORTANCE_HIGH &&
        (Build.VERSION.SDK_INT < 34 || notificationManager.canUseFullScreenIntent())

    private fun actionUri(kind: String, token: String) =
        Uri.Builder().scheme("shomer-phone").authority("call-notification").appendPath(kind).appendPath(token).build()

    private fun publishNotification(
        contact: CallContact?, avatar: Bitmap?, surface: Surface, tag: String, fullscreen: Boolean, alert: Boolean
    ): Boolean {
        val (call, state, channel) = surface
        val token = CallNotificationActions.bind(call, state)
        val ringing = state == Call.STATE_RINGING

        val open = PendingIntent.getActivity(context, 0, CallActivity.getStartIntent(context).apply {
            data = actionUri("open", token)
        }, PendingIntent.FLAG_IMMUTABLE)
        val answer = if (surface.showAnswer) PendingIntent.getActivity(context, 0, CallActivity.getStartIntent(context).apply {
            action = CallNotificationActions.ACTION_ANSWER
            data = actionUri("answer", token)
            putExtra(CallNotificationActions.EXTRA_TOKEN, token)
        }, PendingIntent.FLAG_IMMUTABLE) else null
        val decline = PendingIntent.getBroadcast(context, 0, Intent(context, CallActionReceiver::class.java).apply {
            action = DECLINE_CALL
            data = actionUri("end", token)
            putExtra(CallNotificationActions.EXTRA_TOKEN, token)
        }, PendingIntent.FLAG_IMMUTABLE)

        val statusId = when (state) {
            Call.STATE_RINGING -> R.string.is_calling
            Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_SELECT_PHONE_ACCOUNT -> R.string.dialing
            Call.STATE_HOLDING -> R.string.call_on_hold
            else -> R.string.ongoing_call
        }
        val status = context.getString(statusId)
        val displayName = contact?.name.orEmpty().ifEmpty { context.getString(R.string.unknown_caller) }
        val label = contact?.numberLabel.orEmpty()
        val privateName = if (label.isBlank()) displayName else "$displayName - $label"
        fun view(name: String, thumbnail: Bitmap?) = RemoteViews(context.packageName, R.layout.call_notification).apply {
            setText(R.id.notification_caller_name, name)
            setText(R.id.notification_call_status, status)
            setVisibleIf(R.id.notification_accept_call, answer != null)
            if (answer != null) setOnClickPendingIntent(R.id.notification_accept_call, answer)
            setOnClickPendingIntent(R.id.notification_decline_call, decline)
            if (thumbnail != null) setImageViewBitmap(R.id.notification_thumbnail, thumbnail)
        }
        fun builder() = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_phone_vector)
            .setContentIntent(open)
            .setCategory(Notification.CATEGORY_CALL)
            .setOnlyAlertOnce(!alert)
            .setOngoing(true)
            .setStyle(Notification.DecoratedCustomViewStyle())
        val genericTitle = context.getString(if (ringing) R.string.dpad_incoming_call else R.string.ongoing_call)
        val public = builder()
            .setContentTitle(genericTitle)
            .setCustomContentView(view(genericTitle, null))
            .build()
        val notice = builder()
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setCustomContentView(view(privateName, avatar))
        CoverCallNotification.stateFor(state)?.takeIf { surface.allowCover && context.config.outerScreenCaller }?.let { coverState ->
            // Keep the identity in Android's private title; protocol extras carry no caller data.
            // This is the same Telecom-owned card, never a second alert or a display window.
            notice.setContentTitle(privateName).addExtras(Bundle().apply {
                putInt(CoverCallNotification.EXTRA_VERSION, CoverCallNotification.VERSION)
                putString(CoverCallNotification.EXTRA_STATE, coverState)
            })
        }
        if (state == Call.STATE_ACTIVE && call.details.connectTimeMillis > 0L) {
            notice.setWhen(call.details.connectTimeMillis).setShowWhen(true).setUsesChronometer(true)
        }
        if (fullscreen) notice.setFullScreenIntent(open, true)
        return runCatching { notificationManager.notify(tag, CALL_NOTIFICATION_ID, notice.build()) }.isSuccess
    }

    private fun cancelOtherCallCards(keep: String?) {
        runCatching {
            for (card in notificationManager.activeNotifications) {
                val tag = card.tag
                if (card.id == CALL_NOTIFICATION_ID && tag != keep &&
                    (tag == null || tag.startsWith(CALL_TAG_PREFIX))
                ) notificationManager.cancel(tag, CALL_NOTIFICATION_ID)
            }
        }
    }

    private fun ensureChannel(channel: String) {
        val high = channel == INCOMING_CHANNEL
        val title = if (high) R.string.call_notification_channel_high_priority else R.string.call_notification_channel
        val importance = if (high) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT
        notificationManager.createNotificationChannel(NotificationChannel(channel, context.getString(title), importance).apply {
            // Telecom owns the ringer; refreshing details must not play a second sound.
            setSound(null, null)
        })
    }

    fun cancelNotification() {
        policy.beginRefresh()
        visible = null
        visibleTag?.let { notificationManager.cancel(it, CALL_NOTIFICATION_ID) }
        visibleTag = null
        CallNotificationActions.clear()
        notificationManager.cancel(CALL_NOTIFICATION_ID)
        cancelOtherCallCards(keep = null)
    }
}
