package com.shomer.phone.helpers

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.telecom.PhoneAccount
import android.telecom.TelecomManager
import com.shomer.phone.extensions.isOwnDefaultDialer

/** Fixed enum events and capped counters only: no numbers, subscription IDs, handles, tags, SMS, exception text or times. */
internal object CarrierVoicemailDiagnostics {
    private const val PREFS = "carrier_voicemail_diagnostics_v1"
    private const val HISTORY = "recent_events"
    private const val SESSION_OPEN = "foreground_open"
    const val MAX_HISTORY = 64
    const val MAX_COUNT = 9999

    enum class Event {
        FOREGROUND_OPEN, FOREGROUND_CLOSE, FOREGROUND_INTERRUPTED, FOREGROUND_ACTIVITY_RESUMED,
        RECEIVER_ARRIVED, ROLE_REJECTED, TELECOM_DEFAULT_REJECTED, READ_PHONE_STATE_MISSING,
        ACCOUNT_MISSING, ACCOUNT_WRONG_USER, ACCOUNT_WRONG_PACKAGE, ACCOUNT_INVALID_ID,
        ACCOUNT_NOT_REGISTERED, ACCOUNT_NOT_SIM, ACCOUNT_QUERY_DENIED, ACCOUNT_QUERY_ERROR,
        ACCOUNT_VALID, COUNT_ZERO, COUNT_UNKNOWN, COUNT_OVERFLOW, COUNT_POSITIVE, COUNT_INVALID,
        REFRESH, TRUSTED_ACTION, NO_TRUSTED_ACTION, CARRIER_PERSISTENT,
        PUBLISH_IGNORED, PUBLISH_CLEAR, PUBLISH_ATTEMPT, PUBLISH_RETURNED,
        PUBLISH_ERROR, NOTIFICATIONS_DISABLED, CHANNEL_BLOCKED,
        RECEIVER_ERROR, OBSERVER_STARTED, OBSERVER_STOPPED, OBSERVER_PERMISSION_MISSING,
        OBSERVER_SUBSCRIPTION_QUERY_ERROR, OBSERVER_REGISTERED, OBSERVER_REGISTER_ERROR, OBSERVER_UNREGISTER_ERROR,
        MWI_INITIAL_ON, MWI_INITIAL_OFF, MWI_CHANGED_ON, MWI_CHANGED_OFF,
        MWI_REPEAT_ON, MWI_REPEAT_OFF,
        VVM_PROFILE_UNSUPPORTED, VVM_FILTER_REGISTERED, VVM_FILTER_ERROR, VVM_SMS_RECEIVED,
        VVM_SMS_IGNORED, VVM_COUNT_ZERO, VVM_COUNT_POSITIVE, VVM_SMS_ERROR,
        VVM_SMS_ACCOUNT_MISSING, VVM_SMS_ACCOUNT_OR_ROLE_REJECTED, VVM_SMS_MANAGER_UNAVAILABLE,
        VVM_SMS_PROFILE_UNAVAILABLE, VVM_SMS_PROFILE_MISMATCH, VVM_SMS_FIELDS_MISSING,
        VVM_GRAMMAR_SYNC_NM, VVM_GRAMMAR_SYNC_MBU, VVM_GRAMMAR_SYNC_OTHER, VVM_GRAMMAR_MBOXUPDATE,
        VVM_GRAMMAR_STATUS, VVM_GRAMMAR_UNRECOGNIZED, VVM_GRAMMAR_OTHER, VVM_GRAMMAR_MISSING,
        VVM_COUNT_MISSING, VVM_COUNT_INVALID, VVM_STATE_UNCHANGED, VVM_CLEAR_MWI_RETAINS_ALERT, VVM_MBU_MISSING_COMPAT_CLEAR, VVM_MBU_MISSING_RETAIN, VVM_NM_RESTORED_MISSING_ALERT,
        MAILBOX_PROFILE_AVAILABLE, MAILBOX_PROFILE_UNAVAILABLE, MAILBOX_STATUS_REQUESTED,
        MAILBOX_STATUS_REQUEST_FAILED, MAILBOX_SMS_PERMISSION_DENIED, MAILBOX_SMS_PERMISSION_GRANTED,
        MAILBOX_SMS_SUBMITTED, MAILBOX_SMS_SENT, MAILBOX_SMS_SECURITY_DENIED, MAILBOX_SMS_SEND_FAILED,
        MAILBOX_SMS_NO_SERVICE, MAILBOX_SMS_RADIO_OFF, MAILBOX_SMS_LIMIT, MAILBOX_STATUS_TIMEOUT,
        MAILBOX_STATUS_RECEIVED, MAILBOX_STATUS_REJECTED_ACCOUNT,
        MAILBOX_STATUS_REJECTED_WINDOW, MAILBOX_STATUS_NEEDS_SETUP, MAILBOX_STATUS_UNVERIFIED_SERVER,
        MAILBOX_STATUS_INVALID, MAILBOX_STATUS_UNVERIFIED_LINE, MAILBOX_STATUS_LINE_UNAVAILABLE,
        MAILBOX_STATUS_LINE_CONFLICT, MAILBOX_STATUS_LINE_MISMATCH, MAILBOX_STATUS_ACCEPTED,
        MAILBOX_CREDENTIAL_STORE_FAILED, MAILBOX_HOST_APPROVED, MAILBOX_HOST_NOT_APPROVED,
        MAILBOX_CONSENT_REVOKED, MAILBOX_NETWORK_REQUESTED, MAILBOX_NETWORK_READY,
        MAILBOX_NETWORK_FAILED, MAILBOX_NETWORK_REVOKED,
        MAILBOX_PORT_IMPLICIT_TLS, MAILBOX_PORT_STARTTLS, MAILBOX_DNS_ATTEMPTED, MAILBOX_DNS_OK, MAILBOX_DNS_FAILED,
        MAILBOX_TCP_ATTEMPTED, MAILBOX_TCP_OK, MAILBOX_TCP_FAILED, MAILBOX_TCP_TIMEOUT,
        MAILBOX_GREETING_ATTEMPTED, MAILBOX_GREETING_OK, MAILBOX_GREETING_FAILED,
        MAILBOX_CAPABILITY_ATTEMPTED, MAILBOX_CAPABILITY_OK, MAILBOX_CAPABILITY_FAILED,
        MAILBOX_IMAP_RESPONSE_NO, MAILBOX_IMAP_RESPONSE_BAD, MAILBOX_IMAP_RESPONSE_BYE, MAILBOX_IMAP_RESPONSE_EOF, MAILBOX_IMAP_RESPONSE_INVALID, MAILBOX_IMAP_RESPONSE_WRONG_TAG, MAILBOX_IMAP_CAPABILITY_EMPTY, MAILBOX_IMAP_IO_ERROR,
        MAILBOX_GREETING_CAPABILITY, MAILBOX_GREETING_STARTTLS, MAILBOX_GREETING_NO_CAPABILITY, MAILBOX_GREETING_NO_STARTTLS, MAILBOX_STARTTLS_FIRST_RETRY, MAILBOX_SOCKET_WRITE_FAILED, MAILBOX_SOCKET_FLUSH_FAILED, MAILBOX_SOCKET_READ_FAILED, MAILBOX_SOCKET_TIMEOUT_SETUP_FAILED, MAILBOX_SOCKET_RESET, MAILBOX_SOCKET_PIPE, MAILBOX_SOCKET_CLOSED, MAILBOX_SOCKET_OTHER, MAILBOX_GREETING_TO_SEND_LT_250MS, MAILBOX_GREETING_TO_SEND_LT_1000MS, MAILBOX_GREETING_TO_SEND_GE_1000MS,
        MAILBOX_DNS_IPV4, MAILBOX_DNS_IPV6, MAILBOX_ATTEMPT_IPV4, MAILBOX_ATTEMPT_IPV6, MAILBOX_RETRY_ADDRESS, MAILBOX_RETRY_STARTTLS_FIRST, MAILBOX_OPERATION_DEADLINE,
        MAILBOX_STARTTLS_ATTEMPTED, MAILBOX_STARTTLS_OK, MAILBOX_STARTTLS_FAILED, MAILBOX_READ_TIMEOUT,
        MAILBOX_TLS_ATTEMPTED, MAILBOX_TLS_OK,
        MAILBOX_TLS_REJECTED, MAILBOX_AUTH_ATTEMPTED, MAILBOX_AUTH_DIGEST_MD5, MAILBOX_AUTH_LOGIN, MAILBOX_AUTH_OK, MAILBOX_AUTH_REJECTED,
        MAILBOX_OPEN_OK, MAILBOX_IMAP_FAILED, MAILBOX_SYNC_QUEUED, MAILBOX_SYNC_SUPERSEDED, MAILBOX_SYNC_AUTHORITATIVE,
        MAILBOX_SYNC_ATTENTION, MAILBOX_SYNC_BACKOFF, MAILBOX_SYNC_ATTEMPTED, MAILBOX_SYNC_OK,
        MAILBOX_SYNC_FAILED, MAILBOX_SYNC_EMPTY, MAILBOX_AUDIO_ATTEMPTED, MAILBOX_AUDIO_OK,
        MAILBOX_AUDIO_FAILED, MAILBOX_MUTATION_PENDING, MAILBOX_MUTATION_CONFIRMED,
        MAILBOX_MUTATION_FAILED
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun hasPhonePermission(context: Context) =
        context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
    fun roleHeld(context: Context): Boolean? = runCatching { context.isOwnDefaultDialer() }.getOrNull()
    fun telecomDefault(context: Context): Boolean? = runCatching {
        context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage == context.packageName
    }.getOrNull()
    fun boundedCount(old: Int): Int = old.coerceIn(0, MAX_COUNT - 1) + 1
    fun safeHistory(raw: String?): List<Event> = raw.orEmpty().takeLast(MAX_HISTORY * 48)
        .split(',').mapNotNull { token -> Event.values().firstOrNull { it.name == token } }.takeLast(MAX_HISTORY)
    fun boundedHistory(raw: String?, event: Event) =
        (safeHistory(raw) + event).takeLast(MAX_HISTORY).joinToString(",") { it.name }

    /** Diagnostic I/O must never block normal carrier handling with an exception. */
    @Synchronized fun record(context: Context, event: Event) {
        runCatching {
            val p = prefs(context)
            p.edit().putInt(event.name, boundedCount(p.getInt(event.name, 0)))
                .putString(HISTORY, boundedHistory(p.getString(HISTORY, ""), event)).apply()
        }
    }
    @Synchronized fun count(context: Context, event: Event): Int =
        runCatching { prefs(context).getInt(event.name, 0).coerceIn(0, MAX_COUNT) }.getOrDefault(0)
    @Synchronized fun history(context: Context): List<Event> =
        runCatching { safeHistory(prefs(context).getString(HISTORY, "")) }.getOrDefault(emptyList())

    /** No fake CLOSE on force-stop: next actual foreground opening notes an interrupted previous session. */
    @Synchronized fun beginForeground(context: Context) {
        runCatching {
            val p = prefs(context)
            if (p.getBoolean(SESSION_OPEN, false)) record(context, Event.FOREGROUND_INTERRUPTED)
            p.edit().putBoolean(SESSION_OPEN, true).apply()
            record(context, Event.FOREGROUND_OPEN)
        }
    }
    @Synchronized fun endForeground(context: Context) {
        runCatching {
            record(context, Event.FOREGROUND_CLOSE)
            prefs(context).edit().putBoolean(SESSION_OPEN, false).apply()
        }
    }

    /** Debug fixture only; no public receiver exposes this reset. */
    @Synchronized fun resetForFixture(context: Context) {
        check(context.packageName.endsWith(".debug"))
        prefs(context).edit().clear().apply()
    }

    private fun tri(value: Boolean?) = when (value) {
        true -> "yes"
        false -> "no"
        null -> "unavailable"
    }

    @SuppressLint("MissingPermission")
    private fun accountSummary(context: Context): String = runCatching {
        val tm = checkNotNull(context.getSystemService(TelecomManager::class.java))
        val handles = tm.callCapablePhoneAccounts
        var sim = 0
        var known = 0
        var enabled = 0
        var missing = 0
        for (handle in handles.take(32)) {
            val account = tm.getPhoneAccount(handle)
            if (account == null) { missing++; continue }
            if (account.hasCapabilities(PhoneAccount.CAPABILITY_SIM_SUBSCRIPTION)) {
                sim++
                if (CarrierVoicemailNotifier.isOwnSimIdentity(handle)) known++
                if (account.isEnabled) enabled++
            }
        }
        "Call-capable accounts: " + handles.size.coerceAtMost(32) +
            (if (handles.size > 32) "+" else "") +
            "\nSIM-capable: $sim\nKnown SIM identity: $known\nEnabled SIM accounts: $enabled\nUnavailable accounts: $missing"
    }.getOrElse { "Call-capable accounts: unavailable (" + (if (it is SecurityException) "permission" else "query error") + ")" }

    private fun notificationSummary(context: Context): String = runCatching {
        val nm = checkNotNull(context.getSystemService(NotificationManager::class.java))
        val channel = nm.getNotificationChannel(CarrierVoicemailNotifier.CHANNEL_ID)
        val own = nm.activeNotifications.count {
            it.id == CarrierVoicemailNotifier.NOTIFICATION_ID &&
                it.notification.channelId == CarrierVoicemailNotifier.CHANNEL_ID
        }
        val importance = when (channel?.importance) {
            null -> "not created"
            NotificationManager.IMPORTANCE_NONE -> "blocked"
            NotificationManager.IMPORTANCE_MIN -> "min"
            NotificationManager.IMPORTANCE_LOW -> "low"
            NotificationManager.IMPORTANCE_DEFAULT -> "default"
            NotificationManager.IMPORTANCE_HIGH -> "high"
            else -> "other"
        }
        "Notifications enabled: " + tri(nm.areNotificationsEnabled()) +
            "\nVoicemail channel: $importance\nChannel allows badge: " + tri(channel?.canShowBadge()) +
            "\nActive own voicemail alerts: " + own.coerceAtMost(32)
    }.getOrElse { "Notifications: unavailable" }

    fun summary(context: Context): String = buildString {
        appendLine("Default dialer role: " + tri(roleHeld(context)))
        appendLine("Telecom default matches: " + tri(telecomDefault(context)))
        appendLine("READ_PHONE_STATE: " + tri(hasPhonePermission(context)))
        appendLine("SEND_SMS: " + tri(context.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED))
        appendLine(accountSummary(context))
        appendLine(notificationSummary(context))
    }

    @Synchronized fun evidence(context: Context): String = buildString {
        appendLine("Receiver / observer counters (since diagnostic update)")
        for (event in Event.values()) appendLine(event.name + ": " + count(context, event))
        appendLine("Latest $MAX_HISTORY event categories (oldest first):")
        val events = history(context)
        appendLine(if (events.isEmpty()) "none" else events.joinToString("\n") { it.name })
    }
}
