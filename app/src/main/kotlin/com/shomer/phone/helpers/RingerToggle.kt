package com.shomer.phone.helpers

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.provider.Settings
import android.widget.Toast
import com.shomer.phone.R
import com.shomer.phone.extensions.config
import org.fossify.commons.extensions.toast

/**
 * Hold # (alone in the dial pad, or on the launcher's Home screen): the ringer to vibrate, or from vibrate back to
 * the mode it had before (ring, unless it was silent), with a toast saying the new mode.
 */
internal fun Context.toggleRingerVibrate() {
    val audioManager = getSystemService(AudioManager::class.java) ?: return
    val current = audioManager.ringerMode
    val target = if (current == AudioManager.RINGER_MODE_VIBRATE) {
        config.ringerBeforeVibrate.takeIf { it != AudioManager.RINGER_MODE_VIBRATE } ?: AudioManager.RINGER_MODE_NORMAL
    } else {
        AudioManager.RINGER_MODE_VIBRATE
    }
    try {
        audioManager.ringerMode = target
    } catch (e: SecurityException) {
        // leaving or entering silent counts as Do Not Disturb: Android asks for that access first
        toast(R.string.port_vibrate_needs_dnd, Toast.LENGTH_LONG)
        try {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
        }
        return
    }
    if (target == AudioManager.RINGER_MODE_VIBRATE) {
        config.ringerBeforeVibrate = current
    }
    toast(
        when (audioManager.ringerMode) {
            AudioManager.RINGER_MODE_VIBRATE -> R.string.port_ringer_vibrate
            AudioManager.RINGER_MODE_SILENT -> R.string.port_ringer_silent
            else -> R.string.port_ringer_normal
        }
    )
}
