package org.fossify.phone.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import org.fossify.phone.R
import org.fossify.commons.extensions.notificationManager
import org.fossify.phone.helpers.CallRecorder

/** Keeps a call recording going while the screen is off or the call screen is left, with a small notification. */
class RecorderService : Service() {
    companion object {
        const val ACTION_STOP = "org.fossify.phone.RECORDER_STOP"
        private const val CHANNEL_ID = "port_call_recording"
        private const val NOTIFICATION_ID = 7741
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            CallRecorder.stopNow(this)
            finish()
            return START_NOT_STICKY
        }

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
            CallRecorder.stopNow(this)
            stopSelf()
            return START_NOT_STICKY
        }

        if (!CallRecorder.isRecording && !CallRecorder.startNow(this)) {
            finish()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        CallRecorder.stopNow(this)
        super.onDestroy()
    }

    private fun finish() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
}
