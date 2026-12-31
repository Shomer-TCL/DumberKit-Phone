package com.shomer.phone.helpers

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.telephony.PhoneStateListener
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics as Diag
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics.Event

/** Foreground-only observation of Android's public MWI boolean. Never publishes or modifies voicemail. */
@Suppress("DEPRECATION")
internal class VoicemailMwiObserver(private val context: Context, private val onChange: () -> Unit) {
    private data class Registration(val manager: TelephonyManager, val listener: PhoneStateListener)
    private data class Reading(var initial: Boolean? = null, var latest: Boolean? = null, var changes: Int = 0)
    private val handler = Handler(Looper.getMainLooper())
    private val registrations = arrayListOf<Registration>()
    private val readings = arrayListOf<Reading>()
    private var generation = 0
    private var defaultOnly = false
    var isActive = false
        private set
    private val timeout = Runnable { stop(); onChange() }

    @SuppressLint("MissingPermission")
    fun start() {
        stop()
        readings.clear()
        defaultOnly = false
        if (!Diag.hasPhonePermission(context)) {
            Diag.record(context, Event.OBSERVER_PERMISSION_MISSING)
            onChange()
            return
        }
        val tm = context.getSystemService(TelephonyManager::class.java) ?: run {
            Diag.record(context, Event.OBSERVER_REGISTER_ERROR)
            onChange()
            return
        }
        val subscriptions = runCatching {
            context.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList.orEmpty()
                .map { it.subscriptionId }.distinct().take(8)
        }.onFailure { Diag.record(context, Event.OBSERVER_SUBSCRIPTION_QUERY_ERROR) }.getOrDefault(emptyList())
        // If enumeration unavailable, capture genuine default manager state rather than guess subscriptions.
        val managers = if (subscriptions.isEmpty()) {
            defaultOnly = true
            listOf(tm)
        } else subscriptions.mapNotNull { sub ->
            runCatching { tm.createForSubscriptionId(sub) }.onFailure {
                Diag.record(context, Event.OBSERVER_REGISTER_ERROR)
            }.getOrNull()
        }
        isActive = true
        val capturedGeneration = ++generation
        Diag.record(context, Event.OBSERVER_STARTED)
        for (manager in managers) {
            val reading = Reading()
            readings.add(reading)
            val listener = object : PhoneStateListener() {
                override fun onMessageWaitingIndicatorChanged(mwi: Boolean) {
                    if (!isActive || generation != capturedGeneration) return
                    val previous = reading.latest
                    val event = when {
                        previous == null -> if (mwi) Event.MWI_INITIAL_ON else Event.MWI_INITIAL_OFF
                        previous != mwi -> if (mwi) Event.MWI_CHANGED_ON else Event.MWI_CHANGED_OFF
                        else -> if (mwi) Event.MWI_REPEAT_ON else Event.MWI_REPEAT_OFF
                    }
                    if (reading.initial == null) reading.initial = mwi
                    if (previous != null && previous != mwi) reading.changes = Diag.boundedCount(reading.changes)
                    reading.latest = mwi
                    Diag.record(context, event)
                    onChange()
                }
            }
            runCatching {
                manager.listen(listener, PhoneStateListener.LISTEN_MESSAGE_WAITING_INDICATOR)
                registrations.add(Registration(manager, listener))
                Diag.record(context, Event.OBSERVER_REGISTERED)
            }.onFailure { Diag.record(context, Event.OBSERVER_REGISTER_ERROR) }
        }
        if (registrations.isEmpty()) stop() else handler.postDelayed(timeout, 120_000L)
        onChange()
    }
    fun stop() {
        handler.removeCallbacks(timeout)
        generation++
        val wasActive = isActive
        isActive = false
        registrations.forEach { runCatching { it.manager.listen(it.listener, PhoneStateListener.LISTEN_NONE) } }
        registrations.clear()
        if (wasActive) Diag.record(context, Event.OBSERVER_STOPPED)
    }
    private fun label(value: Boolean?) = when (value) { true -> "waiting"; false -> "not waiting"; null -> "no callback" }

    /** Generic ordinal only; never subscription ID or other SIM metadata. */
    fun report(): String = buildString {
        appendLine("MWI monitor: " + if (isActive) "running (2 minute limit)" else "stopped")
        if (readings.isEmpty()) appendLine("No monitor readings yet.")
        for ((index, reading) in readings.withIndex()) {
            appendLine((if (defaultOnly) "Default SIM" else "SIM " + (index + 1)) +
                ": initial " + label(reading.initial) + ", latest " + label(reading.latest) +
                "; changes " + reading.changes)
        }
    }
}
