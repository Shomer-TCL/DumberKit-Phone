package com.shomer.phone.helpers

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.CarrierConfigManager
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import com.shomer.phone.R
import com.shomer.phone.activities.CarrierVoicemailActionActivity
import com.shomer.phone.extensions.isOwnDefaultDialer
import com.shomer.phone.receivers.CarrierVoicemailDismissReceiver
import java.security.MessageDigest
import java.util.UUID
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics as Diag
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics.Event

/** Carrier message-waiting-indicator notices, separate from missed calls and visual voicemail rows. */
internal object CarrierVoicemailNotifier {
    const val CHANNEL_ID = "carrier_voicemail"
    const val NOTIFICATION_ID = 47
    const val EXTRA_ACCOUNT = "voicemail_account"
    const val EXTRA_TOKEN = "voicemail_token"
    const val EXTRA_SYSTEM_ACTION = "voicemail_system_action"
    const val EXTRA_SETTINGS = "voicemail_settings"
    private const val PREFS = "carrier_voicemail_events"
    private const val TAG_PREFIX = "carrier-voicemail-"
    private val phonePackages = setOf("com.android.phone", "com.tct.phone")
    private val actionPackages = phonePackages + setOf("android", "com.android.server.telecom")

    fun isDefault(context: Context): Boolean = runCatching {
        context.isOwnDefaultDialer() &&
            context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage == context.packageName
    }.getOrDefault(false)

    /** Exact existing checks with redacted reasons; policy remains identical. */
    fun identityRejection(account: PhoneAccountHandle): Event? = when {
        account.userHandle != Process.myUserHandle() -> Event.ACCOUNT_WRONG_USER
        account.componentName.packageName !in phonePackages -> Event.ACCOUNT_WRONG_PACKAGE
        account.id.isBlank() || account.id.length > 512 -> Event.ACCOUNT_INVALID_ID
        else -> null
    }

    fun isOwnSimIdentity(account: PhoneAccountHandle): Boolean = identityRejection(account) == null

    @SuppressLint("MissingPermission")
    fun knownSimRejection(context: Context, account: PhoneAccountHandle, forCall: Boolean = false): Event? {
        identityRejection(account)?.let { return it }
        return try {
            val telecom = context.getSystemService(TelecomManager::class.java) ?: return Event.ACCOUNT_QUERY_ERROR
            val phone = telecom.getPhoneAccount(account) ?: return Event.ACCOUNT_NOT_REGISTERED
            when {
                !phone.hasCapabilities(PhoneAccount.CAPABILITY_SIM_SUBSCRIPTION) -> Event.ACCOUNT_NOT_SIM
                forCall && (!phone.isEnabled || account !in telecom.callCapablePhoneAccounts) -> Event.ACCOUNT_NOT_REGISTERED
                else -> null
            }
        } catch (_: SecurityException) {
            Event.ACCOUNT_QUERY_DENIED
        } catch (_: Throwable) {
            Event.ACCOUNT_QUERY_ERROR
        }
    }

    fun isKnownSim(context: Context, account: PhoneAccountHandle, forCall: Boolean = false): Boolean =
        knownSimRejection(context, account, forCall) == null

    /** Only a PendingIntent created by an installed system telephony service for this user. */
    fun trustedAction(context: Context, action: PendingIntent?): PendingIntent? = runCatching {
        val candidate = action ?: return@runCatching null
        val creator = candidate.creatorPackage ?: return@runCatching null
        if (creator !in actionPackages || candidate.creatorUserHandle != Process.myUserHandle()) return@runCatching null
        val info = context.packageManager.getApplicationInfo(creator, 0)
        candidate.takeIf {
            info.uid == it.creatorUid &&
                info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0 &&
                (Build.VERSION.SDK_INT < 31 || it.isActivity)
        }
    }.getOrNull()

    /** Do not put subscriber/account identifiers, phone numbers or message contents into notification tags. */
    fun tag(account: PhoneAccountHandle): String {
        val data = account.componentName.flattenToString() + "\u0000" + account.id + "\u0000" + account.userHandle.toString()
        return TAG_PREFIX + MessageDigest.getInstance("SHA-256").digest(data.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun tokenKey(tag: String) = "$tag.token"
    private fun dismissedKey(tag: String) = "$tag.dismissed"

    // A notify() call may take a moment to appear in activeNotifications. The short
    // process-local guard avoids reposting a duplicate received immediately afterward.
    private val lastPosted = mutableMapOf<String, Long>()
    private const val POST_SETTLE_MS = 3000L

    @Synchronized
    fun missingUndismissedNotice(context: Context, account: PhoneAccountHandle): Boolean = runCatching {
        val tag = tag(account)
        if (prefs(context).getBoolean(dismissedKey(tag), false)) return@runCatching false
        if (lastPosted[tag]?.let { android.os.SystemClock.elapsedRealtime() - it < POST_SETTLE_MS } == true)
            return@runCatching false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return@runCatching false
        manager.activeNotifications.none {
            it.id == NOTIFICATION_ID && it.tag == tag && it.notification.channelId == CHANNEL_ID
        }
    }.getOrDefault(false)

    @Synchronized
    fun isCurrent(context: Context, account: PhoneAccountHandle, token: String?): Boolean {
        val tag = tag(account)
        return !prefs(context).getBoolean(dismissedKey(tag), false) &&
            CarrierVoicemailPolicy.current(token, prefs(context).getString(tokenKey(tag), null))
    }

    /** Once dismissed, an old refresh cannot resurrect it; an actual new MWI can. */
    @Synchronized
    fun dismiss(context: Context, account: PhoneAccountHandle, token: String?) {
        if (!isCurrent(context, account, token)) return
        prefs(context).edit().putBoolean(dismissedKey(tag(account)), true).apply()
    }

    @Synchronized
    fun cancelOwn(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.activeNotifications.filter { it.id == NOTIFICATION_ID && it.tag?.startsWith(TAG_PREFIX) == true &&
            it.notification.channelId == CHANNEL_ID }.forEach { manager.cancel(it.tag, it.id) }
        prefs(context).edit().clear().apply()
        lastPosted.clear()
    }

    /** Preserve an explicit carrier persistence requirement (default is dismissible). */
    @SuppressLint("MissingPermission")
    fun persistent(context: Context, account: PhoneAccountHandle): Boolean = runCatching {
        val tm = context.getSystemService(TelephonyManager::class.java) ?: return@runCatching false
        val config = if (Build.VERSION.SDK_INT >= 30) {
            val sid = tm.getSubscriptionId(account)
            context.getSystemService(CarrierConfigManager::class.java)?.getConfigForSubId(sid)
        } else null
        config?.getBoolean(CarrierConfigManager.KEY_VOICEMAIL_NOTIFICATION_PERSISTENT_BOOL, false) == true
    }.getOrDefault(false)

    /** Called synchronously in broadcast order. Only the protected receiver validates public inputs.
     * The internal debug fixture exercises this publisher directly, never as a production broadcast. */
    @Synchronized
    fun publish(context: Context, account: PhoneAccountHandle, count: Int, refresh: Boolean,
                persistent: Boolean, systemAction: PendingIntent?, opensSettings: Boolean, visualInbox: Boolean = false) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: run {
            Diag.record(context, Event.PUBLISH_ERROR)
            return
        }
        val tag = tag(account)
        val saved = prefs(context)
        val decision = CarrierVoicemailPolicy.decision(count, refresh, saved.getBoolean(dismissedKey(tag), false))
        if (decision == CarrierVoicemailPolicy.Decision.IGNORE) {
            Diag.record(context, Event.PUBLISH_IGNORED)
            return
        }
        if (decision == CarrierVoicemailPolicy.Decision.CLEAR) {
            manager.cancel(tag, NOTIFICATION_ID)
            lastPosted.remove(tag)
            saved.edit().remove(tokenKey(tag)).remove(dismissedKey(tag)).apply()
            Diag.record(context, Event.PUBLISH_CLEAR)
            return
        }
        val token = if (decision == CarrierVoicemailPolicy.Decision.POST_REFRESH)
            saved.getString(tokenKey(tag), null) ?: UUID.randomUUID().toString()
        else UUID.randomUUID().toString()

        // If the channel already exists, leave its user-controlled ringtone, vibration and importance alone.
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val tm = context.getSystemService(TelephonyManager::class.java)
            val sound = runCatching { tm?.getVoicemailRingtoneUri(account) }.getOrElse {
                Settings.System.DEFAULT_NOTIFICATION_URI
            }
            val channel = NotificationChannel(CHANNEL_ID, context.getString(R.string.port_carrier_voicemail_channel),
                NotificationManager.IMPORTANCE_DEFAULT).apply {
                setShowBadge(false)
                setSound(sound, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                enableVibration(runCatching { tm?.isVoicemailVibrationEnabled(account) == true }.getOrDefault(false))
            }
            manager.createNotificationChannel(channel)
        }
        // One card per SIM; stale dismiss or tap cannot consume a newer event.
        fun details(intent: Intent, action: String) = intent.setData(Uri.Builder().scheme("shomer-phone")
            .authority("carrier-voicemail").appendPath(action).appendPath(tag).appendPath(token).build())
            .putExtra(EXTRA_ACCOUNT, account).putExtra(EXTRA_TOKEN, token)
        val click = details(Intent(context, CarrierVoicemailActionActivity::class.java), "open")
            .putExtra(EXTRA_SYSTEM_ACTION, trustedAction(context, systemAction)).putExtra(EXTRA_SETTINGS, opensSettings)
        val delete = details(Intent(context, CarrierVoicemailDismissReceiver::class.java), "dismiss")
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val title = if (count <= 1) context.getString(R.string.port_carrier_voicemail_new)
            else context.resources.getQuantityString(R.plurals.port_carrier_voicemail_many, count, count)
        fun builder() = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_voicemail)
            .setContentTitle(title)
            .setContentText(context.getString(if (opensSettings) R.string.port_carrier_voicemail_setup
                else if (visualInbox) R.string.port_visual_voicemail else R.string.port_voicemail_call))
            .setCategory(Notification.CATEGORY_STATUS)
            .setWhen(System.currentTimeMillis())
            .setNumber(count.coerceAtLeast(0))
            .setAutoCancel(false)
            .setOngoing(persistent)
            .setOnlyAlertOnce(refresh)
            .setSilent(refresh)
            .setContentIntent(PendingIntent.getActivity(context, 0, click, flags))
            .setDeleteIntent(PendingIntent.getBroadcast(context, 0, delete, flags))
        saved.edit().putString(tokenKey(tag), token).putBoolean(dismissedKey(tag), false).apply()
        // Record notification state without changing it. A successful notify() return does not prove a visible card.
        runCatching {
            if (!manager.areNotificationsEnabled()) Diag.record(context, Event.NOTIFICATIONS_DISABLED)
            if (manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE)
                Diag.record(context, Event.CHANNEL_BLOCKED)
        }
        Diag.record(context, Event.PUBLISH_ATTEMPT)
        manager.notify(tag, NOTIFICATION_ID, builder().setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(builder().build()).build())
        val postedNow = android.os.SystemClock.elapsedRealtime()
        lastPosted.entries.removeAll { postedNow - it.value >= POST_SETTLE_MS }
        lastPosted[tag] = postedNow
        Diag.record(context, Event.PUBLISH_RETURNED)
    }
}
