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
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import android.widget.RemoteViews
import org.fossify.commons.extensions.notificationManager
import org.fossify.commons.extensions.setText
import org.fossify.commons.extensions.setVisibleIf
import com.shomer.phone.R
import com.shomer.phone.activities.CallActivity
import com.shomer.phone.extensions.getStateCompat
import com.shomer.phone.models.CallContact
import com.shomer.phone.receivers.CallActionReceiver

class CallNotificationManager(private val context: Context) {
    companion object {
        private const val CALL_NOTIFICATION_ID = 42
        const val ONGOING_CHANNEL = "simple_dialer_call"
        const val INCOMING_CHANNEL = "simple_dialer_call_high_priority"
    }

    private val notificationManager = context.notificationManager
    private val callContactAvatarHelper = CallContactAvatarHelper(context)
    private val main = Handler(Looper.getMainLooper())
    private val policy = CallNotificationPolicy()
    private data class Surface(
        val call: Call, val state: Int, val channel: String, val identity: CallCallerFingerprint, val showAnswer: Boolean
    )
    private var visible: Surface? = null

    /** Never wait on the contacts provider before putting call controls on screen. */
    fun setupNotification(lowPriority: Boolean = false) {
        val call = CallManager.getPrimaryCall()
        val state = call.getStateCompat()
        when (CallNotificationPolicy.refresh(state, CallManager.hasLiveCallForNotification())) {
            CallNotificationPolicy.Refresh.CLEAR -> {
                cancelNotification()
                return
            }
            CallNotificationPolicy.Refresh.KEEP -> return
            CallNotificationPolicy.Refresh.UPDATE -> Unit
        }
        if (call == null) return
        val high = state == Call.STATE_RINGING && !lowPriority
        val channel = if (high) INCOMING_CHANNEL else ONGOING_CHANNEL
        ensureChannel(channel)
        val surface = Surface(call, state, channel, CallCallerFingerprint.capture(call),
            state == Call.STATE_RINGING && CallManager.canAnswerWithoutEnding(call))
        val previous = visible
        if (surface == previous) return
        val request = policy.beginRefresh()
        val freshRinging = state == Call.STATE_RINGING && (previous?.call !== call || previous.state != state)
        val fsi = high && (freshRinging || previous?.channel != INCOMING_CHANNEL) && canShowFullScreen()
        // Even an identity change on the same Call publishes a blank placeholder first.
        // No stale name or photo remains after Telecom changes its presentation.
        publishNotification(null, null, surface, fullscreen = fsi, alert = freshRinging)
        visible = surface
        getCallContact(context.applicationContext, call) { contact ->
            val avatar = callContactAvatarHelper.getCallContactAvatar(contact)
            main.post {
                val current = CallManager.getPrimaryCall()
                if (policy.shouldPublish(request, call, state, current, current.getStateCompat())) {
                    // Enrichment is silent and must not open a second full-screen window.
                    publishNotification(contact, avatar, surface, fullscreen = false, alert = false)
                }
            }
        }
    }

    fun canShowFullScreen(): Boolean {
        ensureChannel(INCOMING_CHANNEL)
        if (!notificationManager.areNotificationsEnabled()) return false
        val channel = notificationManager.getNotificationChannel(INCOMING_CHANNEL) ?: return false
        if (channel.importance < NotificationManager.IMPORTANCE_HIGH) return false
        if (Build.VERSION.SDK_INT >= 28 && channel.group?.let {
            notificationManager.getNotificationChannelGroup(it)?.isBlocked
        } == true) return false
        return Build.VERSION.SDK_INT < 34 || notificationManager.canUseFullScreenIntent()
    }

    private fun actionUri(kind: String, token: String) =
        Uri.Builder().scheme("shomer-phone").authority("call-notification").appendPath(kind).appendPath(token).build()

    private fun publishNotification(
        contact: CallContact?, avatar: Bitmap?, surface: Surface, fullscreen: Boolean, alert: Boolean
    ) {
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
        val public = builder()
            .setCustomContentView(view(context.getString(if (ringing) R.string.dpad_incoming_call else R.string.ongoing_call), null))
            .build()
        val notice = builder()
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setCustomContentView(view(privateName, avatar))
        if (state == Call.STATE_ACTIVE && call.details.connectTimeMillis > 0L) {
            notice.setWhen(call.details.connectTimeMillis).setShowWhen(true).setUsesChronometer(true)
        }
        if (fullscreen) notice.setFullScreenIntent(open, true)
        runCatching { notificationManager.notify(CALL_NOTIFICATION_ID, notice.build()) }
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
        CallNotificationActions.clear()
        notificationManager.cancel(CALL_NOTIFICATION_ID)
    }
}
