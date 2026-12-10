package com.shomer.phone.helpers

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager.IMPORTANCE_DEFAULT
import android.app.NotificationManager.IMPORTANCE_HIGH
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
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
        private const val ACCEPT_CALL_CODE = 0
        private const val DECLINE_CALL_CODE = 1
    }

    private val notificationManager = context.notificationManager
    private val callContactAvatarHelper = CallContactAvatarHelper(context)

    // Service callbacks run on main; contact and avatar work may complete on a worker.
    private val main = Handler(Looper.getMainLooper())
    private val policy = CallNotificationPolicy()

    fun setupNotification(lowPriority: Boolean = false) {
        val call = CallManager.getPrimaryCall()
        val state = call.getStateCompat()
        val request = policy.beginRefresh()
        when (CallNotificationPolicy.refresh(state, CallManager.hasLiveCallForNotification())) {
            CallNotificationPolicy.Refresh.CLEAR -> {
                cancelNotification()
                return
            }
            CallNotificationPolicy.Refresh.KEEP -> return
            CallNotificationPolicy.Refresh.UPDATE -> Unit
        }

        getCallContact(context.applicationContext, call) { contact ->
            val avatar = callContactAvatarHelper.getCallContactAvatar(contact)
            main.post {
                val currentCall = CallManager.getPrimaryCall()
                if (call != null && policy.shouldPublish(request, call, state, currentCall, currentCall.getStateCompat())) {
                    publishNotification(contact, avatar, call, state, lowPriority)
                }
            }
        }
    }

    @SuppressLint("NewApi")
    private fun publishNotification(contact: CallContact, avatar: Bitmap?, call: Call, callState: Int, lowPriority: Boolean) {
        val actionToken = CallNotificationActions.bind(call, callState)
        val isHighPriority = callState == Call.STATE_RINGING && !lowPriority
        val channelId =
            if (isHighPriority) "simple_dialer_call_high_priority" else "simple_dialer_call"
        createNotificationChannel(isHighPriority, channelId)

        val openAppIntent = CallActivity.getStartIntent(context)
        val openAppPendingIntent =
            PendingIntent.getActivity(context, 0, openAppIntent, PendingIntent.FLAG_MUTABLE)

        val acceptCallIntent = Intent(context, CallActionReceiver::class.java)
        acceptCallIntent.action = ACCEPT_CALL
        acceptCallIntent.putExtra(CallNotificationActions.EXTRA_TOKEN, actionToken)
        val acceptPendingIntent =
            PendingIntent.getBroadcast(
                context,
                ACCEPT_CALL_CODE,
                acceptCallIntent,
                PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        val declineCallIntent = Intent(context, CallActionReceiver::class.java)
        declineCallIntent.action = DECLINE_CALL
        declineCallIntent.putExtra(CallNotificationActions.EXTRA_TOKEN, actionToken)
        val declinePendingIntent =
            PendingIntent.getBroadcast(
                context,
                DECLINE_CALL_CODE,
                declineCallIntent,
                PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        var callerName = contact.name.ifEmpty { context.getString(R.string.unknown_caller) }
        if (contact.numberLabel.isNotEmpty()) {
            callerName += " - ${contact.numberLabel}"
        }

        val contentTextId = when (callState) {
            Call.STATE_RINGING -> R.string.is_calling
            Call.STATE_DIALING -> R.string.dialing
            Call.STATE_DISCONNECTED -> R.string.call_ended
            Call.STATE_DISCONNECTING -> R.string.call_ending
            else -> R.string.ongoing_call
        }

        val collapsedView = RemoteViews(context.packageName, R.layout.call_notification).apply {
            setText(R.id.notification_caller_name, callerName)
            setText(R.id.notification_call_status, context.getString(contentTextId))
            setVisibleIf(R.id.notification_accept_call, callState == Call.STATE_RINGING)

            setOnClickPendingIntent(R.id.notification_decline_call, declinePendingIntent)
            setOnClickPendingIntent(R.id.notification_accept_call, acceptPendingIntent)

            if (avatar != null) {
                setImageViewBitmap(R.id.notification_thumbnail, avatar)
            }
        }

        val builder = Notification.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_phone_vector)
            .setContentIntent(openAppPendingIntent)
            .setCategory(Notification.CATEGORY_CALL)
            .setCustomContentView(collapsedView)
            .setOngoing(true)
            .setUsesChronometer(callState == Call.STATE_ACTIVE)
            .setChannelId(channelId)
            .setStyle(Notification.DecoratedCustomViewStyle())

        if (isHighPriority) {
            builder.setFullScreenIntent(openAppPendingIntent, true)
        }
        notificationManager.notify(CALL_NOTIFICATION_ID, builder.build())
    }

    fun createNotificationChannel(isHighPriority: Boolean, channelId: String) {
        val name = if (isHighPriority) {
            context.getString(R.string.call_notification_channel_high_priority)
        } else {
            context.getString(R.string.call_notification_channel)
        }

        val importance = if (isHighPriority) IMPORTANCE_HIGH else IMPORTANCE_DEFAULT
        NotificationChannel(channelId, name, importance).apply {
            setSound(null, null)
            notificationManager.createNotificationChannel(this)
        }
    }

    fun cancelNotification() {
        policy.beginRefresh() // Invalidate any pending contact lookup.
        CallNotificationActions.clear()
        notificationManager.cancel(CALL_NOTIFICATION_ID)
    }
}
