package com.shomer.phone.helpers

import android.content.Context
import android.content.pm.PackageManager

/** The role and manifest declarations alone do not grant these system permissions. */
internal object CallPrivileges {
    internal const val CAPTURE_CALL_AUDIO = "android.permission.CAPTURE_AUDIO_OUTPUT"
    internal const val WRITE_SECURE_SETTINGS = "android.permission.WRITE_SECURE_SETTINGS"

    fun canCaptureCallAudio(context: Context) = canCaptureCallAudio(context::checkSelfPermission)

    fun canWriteSecureSettings(context: Context) = canWriteSecureSettings(context::checkSelfPermission)

    internal fun canCaptureCallAudio(checkPermission: (String) -> Int) =
        checkPermission(CAPTURE_CALL_AUDIO) == PackageManager.PERMISSION_GRANTED

    internal fun canWriteSecureSettings(checkPermission: (String) -> Int) =
        checkPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
}
