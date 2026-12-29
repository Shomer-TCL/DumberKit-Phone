package com.shomer.phone.helpers

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.telecom.TelecomManager
import org.fossify.commons.extensions.getSharedPrefs

/**
 * Stock TCL Flip 2 Telecom answers directly on com.tct.intent.action.FLIP_STATE_OPEN
 * when Settings.Global[flip_open_to_answer_call] is 1 (the default). Its decision
 * happens independently of our own lid watcher. Keep that exact verified native
 * setting consistent with the user's Phone option; never change unrelated OEMs.
 */
internal object NativeFlipOpenAnswer {
    const val KEY = "flip_open_to_answer_call"
    private val preferenceLock = Any()
    enum class Result { NOT_APPLICABLE, MATCHED, UPDATED, FAILED }

    internal fun supports(manufacturer: String, model: String, device: String): Boolean =
        manufacturer.equals("TCL", ignoreCase = true) &&
            (model.equals("T408DL", ignoreCase = true) || model.equals("4058G", ignoreCase = true) ||
                device.equals("Gflip6_TF", ignoreCase = true) || device.equals("Gflip6_NA_OM", ignoreCase = true))

    /** The read-back is essential: an ignored/rejected put is not a synchronized setting. */
    internal fun reconcile(
        supported: Boolean,
        enabled: Boolean,
        read: () -> Int,
        canWrite: () -> Boolean,
        write: (Int) -> Boolean
    ): Result {
        if (!supported) return Result.NOT_APPLICABLE
        val expected = if (enabled) 1 else 0
        return runCatching {
            when {
                read() == expected -> Result.MATCHED
                !canWrite() -> Result.FAILED
                !write(expected) -> Result.FAILED
                read() != expected -> Result.FAILED
                else -> Result.UPDATED
            }
        }.getOrDefault(Result.FAILED)
    }

    // Both app UI/provider updates and startup/call reconciliation share one process lock.
    // Read the latest desired preference inside it, never a stale value captured before a toggle.
    fun syncPreference(context: Context): Result = synchronized(preferenceLock) {
        sync(context, context.getSharedPrefs().getBoolean(FLIP_OPEN_ANSWER, true))
    }

    fun changePreference(context: Context, enabled: Boolean): Result = synchronized(preferenceLock) {
        if (!context.getSharedPrefs().edit().putBoolean(FLIP_OPEN_ANSWER, enabled).commit())
            return@synchronized Result.FAILED
        sync(context, enabled)
    }

    private fun sync(context: Context, enabled: Boolean): Result = syncForDevice(
        context, enabled, Build.MANUFACTURER, Build.MODEL, Build.DEVICE
    )

    // The debug-only device fixture supplies an explicit reference identity while exercising the real Settings provider.
    internal fun syncForDevice(context: Context, enabled: Boolean, manufacturer: String, model: String, device: String): Result = reconcile(
        supported = supports(manufacturer, model, device),
        enabled = enabled,
        read = { Settings.Global.getInt(context.contentResolver, KEY, 1) },
        canWrite = {
            // Merely installing a secondary dialer must not change stock Phone's settings.
            val telecom = context.getSystemService(TelecomManager::class.java)
            CallPrivileges.canWriteSecureSettings(context) &&
                telecom?.defaultDialerPackage == context.packageName
        },
        write = { Settings.Global.putInt(context.contentResolver, KEY, it) }
    )
}
