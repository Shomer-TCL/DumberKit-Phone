package com.shomer.phone.helpers

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import android.telecom.TelecomManager
import android.telephony.CarrierConfigManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager

/** Read-only sample of public telephony APIs. Only fixed categories leave this method.
 * No VVM registration, SMS filter changes, network requests, identifiers or message content. */
@Suppress("DEPRECATION")
internal object VoicemailCarrierEnvironment {
    private const val SERVICE_ACTION = "android.telephony.VisualVoicemailService"
    private const val SERVICE_PERMISSION = "android.permission.BIND_VISUAL_VOICEMAIL_SERVICE"

    internal fun protocol(value: String?) = when (value) {
        null, "" -> "none exposed"
        "vvm_type_omtp" -> "OMTP"
        "vvm_type_cvvm" -> "CVVM"
        "vvm_type_vvm3" -> "VVM3"
        else -> "other"
    }
    internal fun prefix(value: String?) = when (value) {
        null, "" -> "not configured"
        "//VZWVVM" -> "Verizon VVM"
        "//VVM" -> "standard VVM"
        else -> "other configured"
    }
    internal fun owner(value: String?, self: String, system: String?, configured: Set<String>?) = when {
        value.isNullOrBlank() -> "none returned"
        value == self -> "Shomer Phone"
        value == "com.android.dialer" -> "original dialer"
        value == system -> "system dialer"
        configured != null && value in configured -> "configured carrier handler"
        else -> "other handler"
    }
    internal fun radio(value: Int) = when (value) {
        TelephonyManager.NETWORK_TYPE_UNKNOWN -> "unknown"
        TelephonyManager.NETWORK_TYPE_GPRS, TelephonyManager.NETWORK_TYPE_EDGE,
        TelephonyManager.NETWORK_TYPE_GSM, TelephonyManager.NETWORK_TYPE_CDMA,
        TelephonyManager.NETWORK_TYPE_1xRTT, TelephonyManager.NETWORK_TYPE_IDEN -> "2G"
        TelephonyManager.NETWORK_TYPE_UMTS, TelephonyManager.NETWORK_TYPE_EVDO_0,
        TelephonyManager.NETWORK_TYPE_EVDO_A, TelephonyManager.NETWORK_TYPE_EVDO_B,
        TelephonyManager.NETWORK_TYPE_HSDPA, TelephonyManager.NETWORK_TYPE_HSUPA,
        TelephonyManager.NETWORK_TYPE_HSPA, TelephonyManager.NETWORK_TYPE_HSPAP,
        TelephonyManager.NETWORK_TYPE_EHRPD, TelephonyManager.NETWORK_TYPE_TD_SCDMA -> "3G"
        TelephonyManager.NETWORK_TYPE_LTE -> "LTE"
        TelephonyManager.NETWORK_TYPE_IWLAN -> "IWLAN"
        TelephonyManager.NETWORK_TYPE_NR -> "NR"
        else -> "other"
    }
    internal fun dataState(value: Int) = when (value) {
        TelephonyManager.DATA_DISCONNECTED -> "disconnected"
        TelephonyManager.DATA_CONNECTING -> "connecting"
        TelephonyManager.DATA_CONNECTED -> "connected"
        TelephonyManager.DATA_SUSPENDED -> "suspended"
        else -> "other"
    }
    private fun tri(value: Boolean?) = when (value) {
        true -> "yes"
        false -> "no"
        null -> "unavailable"
    }
    private fun <T> safe(block: () -> T): T? = runCatching(block).getOrNull()
    private fun flag(config: PersistableBundle?, key: String): Boolean? =
        if (config?.containsKey(key) == true) safe { config.getBoolean(key) } else null
    private fun present(config: PersistableBundle?, key: String): Boolean? =
        if (config == null || !config.containsKey(key)) null else safe { !config.getString(key).isNullOrBlank() }
    private fun configuredOwners(config: PersistableBundle?): Set<String>? = config?.let {
        (listOfNotNull(it.getString("carrier_vvm_package_name_string")) +
            it.getStringArray("carrier_vvm_package_name_string_array").orEmpty()).filter(String::isNotBlank).toSet()
    }

    internal fun configSummary(config: PersistableBundle?): String = buildString {
        if (config == null) {
            appendLine("Carrier configuration: unavailable")
        } else {
            appendLine("Carrier-specific configuration applied: " + tri(safe { CarrierConfigManager.isConfigForIdentifiedCarrier(config) }))
        }
        appendLine("Effective VVM protocol: " + if (config == null) "unavailable" else protocol(config.getString("vvm_type_string")))
        appendLine("VVM prefix category: " + if (config == null) "unavailable" else prefix(config.getString("vvm_client_prefix_string")))
        appendLine("VVM destination configured: " + tri(present(config, "vvm_destination_number_string")))
        appendLine("VVM legacy mode: " + tri(flag(config, "vvm_legacy_mode_enabled_bool")))
        appendLine("VVM cellular data required: " + tri(flag(config, "vvm_cellular_data_required_bool")))
        appendLine("VVM carrier handler configured: " + tri(safe { configuredOwners(config)?.isNotEmpty() }))
        appendLine("Persistent voicemail notification: " + tri(flag(config, "voicemail_notification_persistent_bool")))
        appendLine("VoLTE available per configuration: " + tri(flag(config, "carrier_volte_available_bool")))
    }

    private fun handlers(context: Context, selected: String?): String = runCatching {
        val services = context.packageManager.queryIntentServices(Intent(SERVICE_ACTION), 0)
            .mapNotNull { it.serviceInfo }.filter { it.enabled && it.exported &&
                it.applicationInfo.enabled && it.permission == SERVICE_PERMISSION }
        val packages = services.map { it.packageName }.toSet()
        "Visible protected VVM handler packages: " + packages.size.coerceAtMost(32) +
            "\nShomer Phone protected VVM service: " + tri(context.packageName in packages) +
            "\nFramework-selected owner has visible protected service: " +
            tri(if (selected.isNullOrBlank()) null else selected in packages)
    }.getOrElse { "Visible protected VVM handlers: unavailable" }

    @SuppressLint("MissingPermission")
    fun capture(context: Context): String = buildString {
        appendLine("Upstream carrier / radio snapshot (read-only)")
        appendLine("Protected VVM callbacks and filter registration are counted below; upstream radio logs unavailable.")
        appendLine("VVM configuration is not proof of actual message delivery.")
        if (!CarrierVoicemailDiagnostics.hasPhonePermission(context)) {
            appendLine("Upstream snapshot: READ_PHONE_STATE unavailable")
            return@buildString
        }
        val manager = context.getSystemService(TelephonyManager::class.java)
        val configManager = context.getSystemService(CarrierConfigManager::class.java)
        val systemDialer = safe { context.getSystemService(TelecomManager::class.java)?.systemDialerPackage }
        val subscriptions = safe {
            context.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList.orEmpty()
                .map { it.subscriptionId }.distinct().take(8)
        }
        if (manager == null || subscriptions.isNullOrEmpty()) {
            appendLine("Active subscription enumeration: " + if (subscriptions == null) "unavailable" else "none")
            appendLine(handlers(context, null))
            return@buildString
        }
        for ((index, sub) in subscriptions.withIndex()) {
            appendLine("Carrier snapshot SIM " + (index + 1))
            val tm = safe { manager.createForSubscriptionId(sub) }
            val config = safe { configManager?.getConfigForSubId(sub) }
            append(configSummary(config))
            val selected = if (tm != null) runCatching { tm.visualVoicemailPackageName } else null
            appendLine("Framework VVM owner: " + if (selected == null) "unavailable" else
                selected.fold({ owner(it, context.packageName, systemDialer, safe { configuredOwners(config) }) },
                    { if (it is SecurityException) "permission denied" else "framework query error" }))
            appendLine(handlers(context, selected?.getOrNull()))
            appendLine("Voice radio: " + (safe { tm?.voiceNetworkType?.let(::radio) } ?: "unavailable"))
            appendLine("Data radio: " + (safe { tm?.dataNetworkType?.let(::radio) } ?: "unavailable"))
            appendLine("Data connection: " + (safe { tm?.dataState?.let(::dataState) } ?: "unavailable"))
            appendLine("Network roaming: " + tri(safe { tm?.isNetworkRoaming }))
        }
    }
}
