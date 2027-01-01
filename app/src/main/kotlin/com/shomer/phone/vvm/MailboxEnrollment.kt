package com.shomer.phone.vvm

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.CarrierConfigManager
import android.telephony.TelephonyManager
import android.telephony.VisualVoicemailSms
import android.util.Base64
import com.shomer.phone.helpers.CarrierVoicemailNotifier as Notice
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics as Diag
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics.Event
import com.shomer.phone.helpers.LegacyVvmPolicy
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The protected carrier callback may supply credentials, but does not give permission to authenticate. */
@SuppressLint("MissingPermission")
internal object MailboxEnrollment {
    enum class Status { NONE, WAITING, NO_RESPONSE, NEEDS_SETUP, UNVERIFIED_SERVER, INVALID_RESPONSE, ACCOUNT_UNVERIFIED, REVIEW_HOST, APPROVED }
    private const val STORE = "shomer_vvm_mailbox"
    private const val KEY_PREFIX = "shomer_vvm3_"
    private fun prefs(c: Context) = c.getSharedPreferences(STORE, Context.MODE_PRIVATE)
    private fun tag(a: PhoneAccountHandle) = Notice.tag(a)
    private fun unlocked(c: Context) = c.getSystemService(UserManager::class.java)?.isUserUnlocked == true
    private fun boot(c: Context) = Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1)
    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun alias(a: PhoneAccountHandle) = KEY_PREFIX + tag(a)
    private fun fingerprint(c: Context, a: PhoneAccountHandle): ByteArray? {
        val tm = manager(c, a) ?: return null
        val sid = c.getSystemService(TelephonyManager::class.java)?.getSubscriptionId(a) ?: return null
        if (!android.telephony.SubscriptionManager.isValidSubscriptionId(sid)) return null
        // Bind credentials to the actual account AND the SIM subscription/profile.
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest("${tag(a)}:$sid:${tm.simOperator}:${tm.simCarrierId}".toByteArray())
    }

    private fun fingerprintText(c: Context, a: PhoneAccountHandle): String? =
        fingerprint(c, a)?.let { Base64.encodeToString(it, Base64.NO_WRAP) }

    fun eligibleAccounts(c: Context): List<PhoneAccountHandle> =
        runCatching { c.getSystemService(TelecomManager::class.java)?.callCapablePhoneAccounts.orEmpty()
            .take(16).filter { manager(c, it) != null } }.getOrDefault(emptyList())

    fun recordProfile(c: Context) = Diag.record(c, if (eligibleAccounts(c).isEmpty())
        Event.MAILBOX_PROFILE_UNAVAILABLE else Event.MAILBOX_PROFILE_AVAILABLE)

    fun manager(c: Context, a: PhoneAccountHandle): TelephonyManager? {
        if (Build.VERSION.SDK_INT < 30 || !unlocked(c) || !Notice.isDefault(c) || !Notice.isKnownSim(c, a, true)) return null
        return runCatching {
            val tm = c.getSystemService(TelephonyManager::class.java)?.createForPhoneAccountHandle(a) ?: return null
            val owner = tm.visualVoicemailPackageName
            if (!owner.isNullOrBlank() && owner != c.packageName) return null
            val config = tm.carrierConfig ?: return null
            if (Build.VERSION.SDK_INT >= 29 && !CarrierConfigManager.isConfigForIdentifiedCarrier(config)) return null
            val prefix = LegacyVvmPolicy.prefix(config.getString("vvm_type_string"),
                config.getBoolean("vvm_legacy_mode_enabled_bool"), config.getString("vvm_client_prefix_string"), tm.simOperator)
            if (prefix != "//VZWVVM") return null
            // Stock VVM3 profile: only these protocol fields may request status.
            val destination = config.getString("vvm_destination_number_string")
            if (!destination.isNullOrBlank() && destination != "900080006200") return null
            if (config.getInt("vvm_port_number_int", 0) != 0) return null
            tm
        }.getOrNull()
    }

    /** Call only after a visible user-confirmation dialog. STATUS is not activation. */
    @Synchronized
    fun requestStatus(c: Context, a: PhoneAccountHandle): Boolean {
        val tm = manager(c, a) ?: return false
        val t = tag(a)
        val p = prefs(c)
        val currentBoot = boot(c)
        if (currentBoot < 0) return false
        val now = SystemClock.elapsedRealtime()
        if (p.getInt("$t.boot", -2) == currentBoot &&
            VvmMailboxPolicy.eligible(t, t, now, p.getLong("$t.pending", -1))) return false
        // Do not silently re-enroll or overwrite approved credentials.
        if (load(c, a) != null) return false
        val fingerprint = fingerprintText(c, a) ?: return false
        if (!p.edit().putLong("$t.pending", now).putInt("$t.boot", currentBoot)
                .putString("$t.profile", fingerprint).remove("$t.result").remove("$t.approved").remove("$t.scope").remove("$t.encrypted").commit()) return false
        return runCatching {
            Diag.record(c, Event.MAILBOX_STATUS_REQUESTED)
            tm.sendVisualVoicemailSms("900080006200", 0, "STATUS", null)
            true
        }.getOrElse {
            Diag.record(c, Event.MAILBOX_STATUS_REQUEST_FAILED)
            p.edit().remove("$t.pending").remove("$t.boot").commit(); false
        }
    }

    @Synchronized
    fun acceptStatus(c: Context, sms: VisualVoicemailSms) {
        if (sms.prefix != "STATUS") return
        Diag.record(c, Event.MAILBOX_STATUS_RECEIVED)
        val a = sms.phoneAccountHandle ?: run { Diag.record(c, Event.MAILBOX_STATUS_REJECTED_ACCOUNT); return }
        if (manager(c, a) == null) { Diag.record(c, Event.MAILBOX_STATUS_REJECTED_ACCOUNT); return }
        val t = tag(a)
        val p = prefs(c)
        if (p.getString("$t.profile", null) != fingerprintText(c, a) ||
            p.getInt("$t.boot", -2) != boot(c) ||
            !VvmMailboxPolicy.eligible(t, t, SystemClock.elapsedRealtime(), p.getLong("$t.pending", -1))) {
            Diag.record(c, Event.MAILBOX_STATUS_REJECTED_WINDOW); return
        }
        val f = sms.fields ?: run { Diag.record(c, Event.MAILBOX_STATUS_INVALID); return }
        val fields = listOf("st", "rc", "srv", "ipt", "u", "pw").associateWith { f.getString(it) }
        val credentials = VvmMailboxPolicy.status(fields)
        if (credentials == null) {
            val status = when {
                fields["st"] != "R" || fields["rc"] != "0" -> Status.NEEDS_SETUP
                fields["srv"] == null || VvmMailboxPolicy.approvedHost(fields["srv"]!!) == null -> Status.UNVERIFIED_SERVER
                else -> Status.INVALID_RESPONSE
            }
            Diag.record(c, when(status) {
                Status.NEEDS_SETUP -> Event.MAILBOX_STATUS_NEEDS_SETUP
                Status.UNVERIFIED_SERVER -> Event.MAILBOX_STATUS_UNVERIFIED_SERVER
                else -> Event.MAILBOX_STATUS_INVALID
            })
            p.edit().remove("$t.pending").remove("$t.boot").putString("$t.result", status.name).commit()
            return
        }
        // The carrier may send a valid STATUS format with someone else's mailbox identity.
        // Confirm exact selected line from the framework before storing any credentials.
        if (!subscriberMatches(c, a, credentials.username)) {
            Diag.record(c, Event.MAILBOX_STATUS_UNVERIFIED_LINE)
            p.edit().remove("$t.pending").remove("$t.boot").putString("$t.result", Status.ACCOUNT_UNVERIFIED.name).commit()
            return
        }
        // STATUS does not authenticate its origin. Save encrypted pending credentials only;
        // a later explicit host-review action is required before they become usable.
        val saved = runCatching { save(c, a, credentials) }.getOrDefault(false)
        Diag.record(c, if (saved) Event.MAILBOX_STATUS_ACCEPTED else Event.MAILBOX_CREDENTIAL_STORE_FAILED)
    }

    private fun subscriberMatches(c: Context, a: PhoneAccountHandle, username: String): Boolean {
        val tm = manager(c, a) ?: return false
        val account = runCatching { c.getSystemService(TelecomManager::class.java)?.getPhoneAccount(a) }.getOrNull()
        val numbers = listOfNotNull(
            account?.subscriptionAddress?.takeIf { it.scheme == "tel" }?.schemeSpecificPart,
            account?.address?.takeIf { it.scheme == "tel" }?.schemeSpecificPart,
            runCatching { tm.line1Number }.getOrNull()
        )
        return VvmMailboxPolicy.subscriberMatches(username, numbers)
    }

    private fun save(c: Context, a: PhoneAccountHandle, v: VvmMailboxPolicy.Credentials): Boolean {
        val ks = keyStore()
        val name = alias(a)
        if (!ks.containsAlias(name)) KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }
        val key = ks.getKey(name, null) as? SecretKey ?: return false
        val raw = ByteArrayOutputStream().apply {
            DataOutputStream(this).use { it.writeUTF(v.host); it.writeInt(v.port); it.writeUTF(v.username); it.writeUTF(v.password) }
        }.toByteArray()
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key); updateAAD(fingerprint(c, a) ?: throw IllegalStateException("SIM unavailable")) }
            val encrypted = cipher.doFinal(raw)
            val blob = Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
            val t = tag(a)
            prefs(c).edit().putString("$t.encrypted", blob)
                .remove("$t.pending").remove("$t.boot").remove("$t.approved").remove("$t.result")
                .putString("$t.scope", java.util.UUID.randomUUID().toString().replace("-", "")).commit()
        } finally { raw.fill(0) }
    }

    private fun load(c: Context, a: PhoneAccountHandle): VvmMailboxPolicy.Credentials? = runCatching {
        if (manager(c, a) == null) return null
        val encoded = prefs(c).getString("${tag(a)}.encrypted", null) ?: return null
        if (encoded.length > 4096) return null
        val blob = Base64.decode(encoded, Base64.NO_WRAP)
        if (blob.size <= 28) return null
        val key = keyStore().getKey(alias(a), null) as? SecretKey ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob, 0, 12)); updateAAD(fingerprint(c, a) ?: throw IllegalStateException("SIM unavailable"))
        }
        val raw = cipher.doFinal(blob, 12, blob.size - 12)
        try {
            DataInputStream(ByteArrayInputStream(raw)).use {
                val host = it.readUTF(); val port = it.readInt(); val user = it.readUTF(); val pw = it.readUTF()
                if (it.available() != 0 || VvmMailboxPolicy.approvedHost(host) != host ||
                    (port != 143 && port != 993) || !VvmMailboxPolicy.credentialSafe(user) ||
                    !VvmMailboxPolicy.credentialSafe(pw)) return null
                VvmMailboxPolicy.Credentials(host, port, user, pw)
            }
        } finally { raw.fill(0) }
    }.getOrNull()

    fun status(c: Context, a: PhoneAccountHandle): Status {
        if (manager(c, a) == null) return Status.NONE
        val t = tag(a)
        val p = prefs(c)
        val v = load(c, a)
        if (v != null) return if (p.getString("$t.approved", null) == v.host) Status.APPROVED else Status.REVIEW_HOST
        if (p.contains("$t.pending")) return if (p.getInt("$t.boot", -2) == boot(c) &&
            VvmMailboxPolicy.eligible(t, t, SystemClock.elapsedRealtime(), p.getLong("$t.pending", -1))) Status.WAITING else Status.NO_RESPONSE
        return runCatching { Status.valueOf(p.getString("$t.result", null) ?: Status.NONE.name) }.getOrDefault(Status.NONE)
    }

    /** Pending hostname only, never credential contents. */
    fun hostToReview(c: Context, a: PhoneAccountHandle): String? = load(c, a)?.host

    @Synchronized
    fun approveHost(c: Context, a: PhoneAccountHandle, displayedHost: String): Boolean {
        val host = load(c, a)?.host
        val approved = host != null && displayedHost == host && prefs(c).edit().putString("${tag(a)}.approved", host).commit()
        Diag.record(c, if (approved) Event.MAILBOX_HOST_APPROVED else Event.MAILBOX_HOST_NOT_APPROVED)
        return approved
    }

    fun scope(c: Context, a: PhoneAccountHandle): String? {
        if (approved(c, a) == null) return null
        return prefs(c).getString("${tag(a)}.scope", null)?.takeIf { Regex("[a-f0-9]{32}").matches(it) }
    }

    fun approved(c: Context, a: PhoneAccountHandle): VvmMailboxPolicy.Credentials? {
        val v = load(c, a) ?: return null
        if (!subscriberMatches(c, a, v.username)) return null
        return v.takeIf { prefs(c).getString("${tag(a)}.approved", null) == it.host }
    }

    @Synchronized
    fun forget(c: Context, a: PhoneAccountHandle) {
        val t = tag(a)
        val scope = prefs(c).getString("$t.scope", null)
        prefs(c).edit().remove("$t.pending").remove("$t.boot").remove("$t.approved").remove("$t.encrypted").remove("$t.scope").remove("$t.profile").remove("$t.result").commit()
        runCatching { keyStore().deleteEntry(alias(a)) }
        // Clear only downloaded cache of this source; no network or server deletion.
        if (scope != null) {
            Diag.record(c, Event.MAILBOX_CONSENT_REVOKED)
            MailboxMutationJournal.revoke(c, setOf(scope))
            Thread { runCatching { MailboxProvider.purgeLocal(c.applicationContext, setOf(scope), a) } }.start()
        }
    }

    @Synchronized
    fun clear(c: Context) {
        val scopes = prefs(c).all.filterKeys { it.endsWith(".scope") }.values.filterIsInstance<String>().toSet()
        prefs(c).edit().clear().commit()
        runCatching {
            val ks = keyStore()
            ks.aliases().toList().filter { it.startsWith(KEY_PREFIX) }.forEach(ks::deleteEntry)
        }
        if (scopes.isNotEmpty()) {
            Diag.record(c, Event.MAILBOX_CONSENT_REVOKED)
            MailboxMutationJournal.revoke(c, scopes)
            Thread { runCatching { MailboxProvider.purgeLocal(c.applicationContext, scopes) } }.start()
        }
    }
}
