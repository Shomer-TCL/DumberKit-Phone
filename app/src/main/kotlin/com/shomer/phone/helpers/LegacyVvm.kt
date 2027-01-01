package com.shomer.phone.helpers

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.os.Build
import android.os.PersistableBundle
import android.telephony.CarrierConfigManager
import android.content.Context
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.telephony.VisualVoicemailSmsFilterSettings
import android.telephony.VisualVoicemailSms
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics as Diag
import com.shomer.phone.helpers.CarrierVoicemailNotifier as Notice
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics.Event

/** Uses only the framework-protected carrier VVM path. No SMS receiver, sending, networking, or provisioning. */
@SuppressLint("MissingPermission")
internal object LegacyVvm {
    private const val PREFS = "legacy_carrier_vvm"
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun record(context: Context, event: Event) = Diag.record(context, event)
    private fun manager(context: Context, account: PhoneAccountHandle) =
        context.getSystemService(TelephonyManager::class.java)?.createForPhoneAccountHandle(account)

    private fun identifiedConfig(tm: TelephonyManager): PersistableBundle? =
        tm.carrierConfig?.takeIf { Build.VERSION.SDK_INT < 29 || CarrierConfigManager.isConfigForIdentifiedCarrier(it) }

    private fun profile(context: Context, account: PhoneAccountHandle, tm: TelephonyManager): String? {
        if (!Notice.isDefault(context) || !Notice.isKnownSim(context, account, true)) return null
        // Never replace a different framework-selected carrier service.
        val owner = tm.visualVoicemailPackageName
        if (!owner.isNullOrBlank() && owner != context.packageName) return null
        val config = identifiedConfig(tm) ?: return null
        val protocol = config.getString("vvm_type_string")
        return LegacyVvmPolicy.prefix(protocol, config.getBoolean("vvm_legacy_mode_enabled_bool"),
            config.getString("vvm_client_prefix_string"), tm.simOperator)
    }

    fun register(context: Context, account: PhoneAccountHandle) {
        if (!Notice.isDefault(context) || !Notice.isKnownSim(context, account, true)) return
        runCatching {
            val tm = manager(context, account) ?: return
            // Config not yet loaded is not proof the carrier no longer supports VVM.
            if (identifiedConfig(tm) == null) return
            val prefix = profile(context, account, tm)
            if (prefix == null) {
                // This package's previous filter, if any, must not survive a carrier change.
                if (prefs(context).getBoolean(Notice.tag(account) + ".registered", false)) {
                    tm.setVisualVoicemailSmsFilterSettings(null)
                    val tag = Notice.tag(account)
                    val state = prefs(context)
                    val mwi = state.getInt("$tag.mwi", 0)
                    val vvm = state.getInt("$tag.vvm", 0)
                    state.edit().remove("$tag.vvm").remove("$tag.registered").apply()
                    if (vvm != 0 && LegacyVvmPolicy.merge(mwi, vvm) != mwi) {
                        Notice.publish(context, account, mwi, true, mwi != 0 && Notice.persistent(context, account), null, false)
                    }
                }
                record(context, Event.VVM_PROFILE_UNSUPPORTED)
                return
            }
            // OEM GcsDialer sets only the exact client prefix. The source does not define
            // incoming port/originator allowlists; outbound application ports and numbers
            // are not safe substitutes. Android's matching/parsing remains authoritative.
            tm.setVisualVoicemailSmsFilterSettings(VisualVoicemailSmsFilterSettings.Builder()
                .setClientPrefix(prefix).build())
            prefs(context).edit().putBoolean(Notice.tag(account) + ".registered", true).apply()
            record(context, Event.VVM_FILTER_REGISTERED)
        }.onFailure { record(context, Event.VVM_FILTER_ERROR) }
    }

    fun registerAll(context: Context) {
        if (!Notice.isDefault(context)) {
            if (Diag.roleHeld(context) == false || Diag.telecomDefault(context) == false) clear(context)
            return
        }
        runCatching {
            val accounts = context.getSystemService(TelecomManager::class.java)?.callCapablePhoneAccounts ?: return
            if (accounts.isEmpty()) return // radio may still be initializing; onSimRemoved is the authoritative clear
            val tags = accounts.map(Notice::tag).toSet()
            val state = prefs(context)
            val stale = state.all.keys.map { it.substringBeforeLast('.') }
                .filter { it.startsWith("carrier-voicemail-") && it !in tags }.toSet()
            for (tag in stale) {
                state.edit().remove("$tag.vvm").remove("$tag.mwi").remove("$tag.registered").apply()
                context.getSystemService(NotificationManager::class.java)?.cancel(tag, Notice.NOTIFICATION_ID)
            }
            accounts.take(16).forEach { register(context, it) }
        }
    }

    fun clear(context: Context) {
        runCatching { com.shomer.phone.vvm.MailboxEnrollment.clear(context) }
        prefs(context).edit().clear().apply()
        Notice.cancelOwn(context)
    }

    fun remove(context: Context, account: PhoneAccountHandle) {
        if (!Notice.isOwnSimIdentity(account)) return
        val tag = Notice.tag(account)
        prefs(context).edit().remove("$tag.vvm").remove("$tag.mwi").remove("$tag.registered").apply()
        Notice.publish(context, account, 0, false, false, null, false)
    }

    /** Called before the original publisher; null means active VVM state supersedes redundant MWI. */
    fun effectiveMwi(context: Context, account: PhoneAccountHandle, count: Int): Int? {
        if (count < -1) return count
        val tag = Notice.tag(account)
        val state = prefs(context)
        val registered = state.getBoolean("$tag.registered", false)
        val vvm = state.getInt("$tag.vvm", 0)
        val old = LegacyVvmPolicy.merge(state.getInt("$tag.mwi", 0), vvm)
        state.edit().putInt("$tag.mwi", count).apply()
        val merged = LegacyVvmPolicy.merge(count, vvm)
        if (!registered) return count
        return if (vvm != 0 && merged == old) null else merged
    }

    /** Shared production classification/reporting path tested with synthetic values in debug-only QA. */
    internal fun classifyAndCount(context: Context, event: String?, trigger: String?, syncCount: String?, mailboxCount: String?): Int? {
        val grammar = LegacyVvmPolicy.grammar(event, trigger)
        record(context, when (grammar) {
            LegacyVvmPolicy.Grammar.SYNC_NM -> Event.VVM_GRAMMAR_SYNC_NM
            LegacyVvmPolicy.Grammar.SYNC_MBU -> Event.VVM_GRAMMAR_SYNC_MBU
            LegacyVvmPolicy.Grammar.SYNC_OTHER -> Event.VVM_GRAMMAR_SYNC_OTHER
            LegacyVvmPolicy.Grammar.MBOXUPDATE -> Event.VVM_GRAMMAR_MBOXUPDATE
            LegacyVvmPolicy.Grammar.STATUS -> Event.VVM_GRAMMAR_STATUS
            LegacyVvmPolicy.Grammar.UNRECOGNIZED -> Event.VVM_GRAMMAR_UNRECOGNIZED
            LegacyVvmPolicy.Grammar.OTHER -> Event.VVM_GRAMMAR_OTHER
            LegacyVvmPolicy.Grammar.MISSING -> Event.VVM_GRAMMAR_MISSING
    })
    when (LegacyVvmPolicy.countShape(grammar, syncCount, mailboxCount)) {
        LegacyVvmPolicy.CountShape.MISSING -> record(context, Event.VVM_COUNT_MISSING)
        LegacyVvmPolicy.CountShape.INVALID -> record(context, Event.VVM_COUNT_INVALID)
        else -> Unit
    }
    return LegacyVvmPolicy.count(event, trigger, syncCount, mailboxCount)
    }

    fun receive(context: Context, sms: VisualVoicemailSms) {
        record(context, Event.VVM_SMS_RECEIVED)
        runCatching {
            val account = sms.phoneAccountHandle ?: run {
                record(context, Event.VVM_SMS_ACCOUNT_MISSING); return
            }
            val tm = manager(context, account) ?: run {
                record(context, Event.VVM_SMS_MANAGER_UNAVAILABLE); return
            }
            val profile = profile(context, account, tm) ?: run {
                record(context, if (!Notice.isDefault(context) || !Notice.isKnownSim(context, account, true))
                    Event.VVM_SMS_ACCOUNT_OR_ROLE_REJECTED else Event.VVM_SMS_PROFILE_UNAVAILABLE)
                return
            }
            if (sms.prefix == "MBOXUPDATE" && profile != "//VZWVVM") {
                record(context, Event.VVM_SMS_PROFILE_MISMATCH); return
            }
            val fields = sms.fields ?: run { record(context, Event.VVM_SMS_FIELDS_MISSING); return }
            val trigger = fields.getString("ev")
            val syncCount = fields.getString("c")
            val mailboxCount = fields.getString("m")
            val count = classifyAndCount(context, sms.prefix, trigger, syncCount, mailboxCount)
            if (count == null) {
                record(context, Event.VVM_SMS_IGNORED)
                return
            }
            val tag = Notice.tag(account)
            val state = prefs(context)
            val oldVvm = state.getInt("$tag.vvm", 0)
            val mwi = state.getInt("$tag.mwi", 0)
            val merged = LegacyVvmPolicy.merge(mwi, count)
            val previous = LegacyVvmPolicy.merge(mwi, oldVvm)
            state.edit().putBoolean("$tag.registered", true).putInt("$tag.vvm", count).apply()
            record(context, if (count == 0) Event.VVM_COUNT_ZERO else Event.VVM_COUNT_POSITIVE)
            // Duplicate carrier count updates do not resurrect dismissed notifications or ring again.
            if (merged == previous) {
                record(context, if (count == 0 && mwi != 0) Event.VVM_CLEAR_MWI_RETAINS_ALERT else Event.VVM_STATE_UNCHANGED)
                return
            }
            Notice.publish(context, account, merged, false, merged != 0 && Notice.persistent(context, account),
                null, false)
        }.onFailure { record(context, Event.VVM_SMS_ERROR) }
    }
}
