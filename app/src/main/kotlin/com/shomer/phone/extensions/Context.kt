package com.shomer.phone.extensions

import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.app.role.RoleManager
import android.content.Context
import android.content.Context.KEYGUARD_SERVICE
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorManager
import android.media.AudioManager
import android.net.Uri
import android.os.PowerManager
import android.telecom.TelecomManager
import org.fossify.commons.extensions.launchActivityIntent
import org.fossify.commons.extensions.telecomManager
import org.fossify.commons.helpers.KEY_PHONE
import org.fossify.commons.helpers.isQPlus
import org.fossify.commons.helpers.ensureBackgroundThread
import com.shomer.phone.helpers.Config
import com.shomer.phone.models.SIMAccount

val Context.config: Config get() = Config.newInstance(applicationContext)

val Context.audioManager: AudioManager
    get() = getSystemService(Context.AUDIO_SERVICE) as AudioManager

val Context.powerManager: PowerManager
    get() = getSystemService(Context.POWER_SERVICE) as PowerManager

val Context.keyguardManager: KeyguardManager
    get() = getSystemService(KEYGUARD_SERVICE) as KeyguardManager

@SuppressLint("MissingPermission")
fun Context.getAvailableSIMCardLabels(): List<SIMAccount> {
    val accounts = runCatching { telecomManager.callCapablePhoneAccounts }.getOrDefault(emptyList())
    return accounts.distinct().mapNotNull { handle ->
        runCatching {
            val phoneAccount = telecomManager.getPhoneAccount(handle) ?: return@runCatching null
            if (!phoneAccount.isEnabled || !phoneAccount.supportsUriScheme(android.telecom.PhoneAccount.SCHEME_TEL))
                return@runCatching null
            val address = phoneAccount.address?.schemeSpecificPart.orEmpty()
            val accountName = phoneAccount.label?.toString().orEmpty().ifBlank { getString(com.shomer.phone.R.string.port_call_account_label) }
            val slot = if (android.os.Build.VERSION.SDK_INT >= 30) runCatching slotCheck@{
                val phone = getSystemService(android.telephony.TelephonyManager::class.java)
                val subscriptions = getSystemService(android.telephony.SubscriptionManager::class.java)
                val subId = phone?.getSubscriptionId(handle) ?: return@slotCheck null
                subscriptions?.getActiveSubscriptionInfo(subId)?.simSlotIndex?.takeIf { it >= 0 }
            }.getOrNull() else null
            SIMAccount((slot ?: 0) + 1, handle,
                if (address.isBlank()) accountName else "$accountName ($address)",
                address, phoneAccount.highlightColor, slot)
        }.getOrNull()
    }.mapIndexed { index, sim -> if (sim.slotIndex == null) sim.copy(id = index + 1) else sim }
}

internal fun Context.hasVerifiedSimPair(): Boolean {
    val accounts = getAvailableSIMCardLabels()
    return accounts.size == 2 && accounts.map { it.slotIndex }.toSet() == setOf(0, 1)
}

fun Context.areMultipleSIMsAvailable(): Boolean = getAvailableSIMCardLabels().size > 1

fun Context.clearMissedCalls() {
    ensureBackgroundThread {
        try {
            // notification cancellation triggers MissedCallNotifier.clearMissedCalls() which, in turn,
            // should update the database and reset the cached missed call count in MissedCallNotifier.java
            // https://android.googlesource.com/platform/packages/services/Telecomm/+/master/src/com/android/server/telecom/ui/MissedCallNotifierImpl.java#170
            telecomManager.cancelMissedCallsNotification()
        } catch (ignored: Exception) {
        }
    }
}

fun Context.canLaunchAccountsConfiguration(): Boolean {
    return Intent(TelecomManager.ACTION_CHANGE_PHONE_ACCOUNTS)
        .resolveActivity(packageManager) != null
}

fun Context.launchAccountsConfiguration() {
    startActivity(Intent(TelecomManager.ACTION_CHANGE_PHONE_ACCOUNTS))
}

fun Activity.startAddContactIntent(phoneNumber: String) {
    Intent().apply {
        action = Intent.ACTION_INSERT_OR_EDIT
        type = "vnd.android.cursor.item/contact"
        putExtra(KEY_PHONE, phoneNumber)
        startActivityOnTop(this)
    }
}

/**
 * Commons' isDefaultDialer() is always true for apps whose id doesn't start with com.shomer.phone (or contacts), so
 * under this app's own id it never asked to become the phone app; the real check.
 */
fun Context.isOwnDefaultDialer(): Boolean {
    return if (isQPlus()) {
        val roleManager = getSystemService(RoleManager::class.java)
        roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_DIALER) && roleManager.isRoleHeld(RoleManager.ROLE_DIALER)
    } else {
        (getSystemService(Context.TELECOM_SERVICE) as TelecomManager).defaultDialerPackage == packageName
    }
}

/**
 * A real proximity sensor turns the display off at the ear during calls by itself (the proximity wake lock); only
 * phones without one need the app to switch the display off (device admin, see ScreenOffAdminReceiver).
 */
fun Context.hasProximitySensor(): Boolean {
    val sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return false
    return sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY) != null
}

/**
 * An emergency number (112, 911, 999 ... as the SIM and the network know them). These always go through: no blocking,
 * no SIM question, no number rewriting.
 */
fun Context.isEmergencyNumberHere(number: String?): Boolean {
    val digits = android.telephony.PhoneNumberUtils.stripSeparators(number?.removePrefix("tel:") ?: return false)
    if (digits.isNullOrEmpty()) {
        return false
    }
    return try {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            (getSystemService(Context.TELEPHONY_SERVICE) as android.telephony.TelephonyManager).isEmergencyNumber(digits)
        } else {
            @Suppress("DEPRECATION")
            android.telephony.PhoneNumberUtils.isEmergencyNumber(digits)
        }
    } catch (e: Exception) {
        @Suppress("DEPRECATION")
        android.telephony.PhoneNumberUtils.isEmergencyNumber(digits)
    }
}
