package com.shomer.phone.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.shomer.phone.R
import org.fossify.commons.extensions.notificationManager
import com.shomer.phone.helpers.CallRecorder

/** Keeps a call recording going while the screen is off or the call screen is left, with a small notification. */
class RecorderService : Service() {
    companion object {
        internal const val EXTRA_REQUEST = "com.shomer.phone.RECORDER_REQUEST"
        private const val CHANNEL_ID = "port_call_recording"
        private const val NOTIFICATION_ID = 7741
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val token = intent?.getStringExtra(EXTRA_REQUEST)

        try {
            notificationManager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.port_recordings), NotificationManager.IMPORTANCE_LOW)
            )
            val notification = Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.port_ic_record_vector)
                .setContentTitle(getString(R.string.port_recording_now))
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            CallRecorder.abandonStart(token)
            if (CallRecorder.canStopUnusedService()) stopSelfResult(startId)
            return START_NOT_STICKY
        }

        if (!CallRecorder.startNow(this, token) && CallRecorder.canStopUnusedService()) {
            finish(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        CallRecorder.stopNow(this)
        super.onDestroy()
    }

    private fun finish(startId: Int) {
        if (stopSelfResult(startId)) stopForeground(STOP_FOREGROUND_REMOVE)
    }
}
