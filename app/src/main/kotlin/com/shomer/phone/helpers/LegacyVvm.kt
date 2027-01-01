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

    private data class Profile(val prefix: String, val exactVvm3: Boolean)
    private fun profile(context: Context, account: PhoneAccountHandle, tm: TelephonyManager): Profile? {
        if (!Notice.isDefault(context) || !Notice.isKnownSim(context, account, true)) return null
        // Never replace a different framework-selected carrier service.
        val owner = tm.visualVoicemailPackageName
        if (!owner.isNullOrBlank() && owner != context.packageName) return null
        val config = identifiedConfig(tm) ?: return null
        val protocol = config.getString("vvm_type_string")
        val operator = tm.simOperator
        val prefix = LegacyVvmPolicy.prefix(protocol, config.getBoolean("vvm_legacy_mode_enabled_bool"),
            config.getString("vvm_client_prefix_string"), operator) ?: return null
        return Profile(prefix, LegacyVvmPolicy.exactVvm3(protocol, prefix, operator))
    }

    @Synchronized
    fun register(context: Context, account: PhoneAccountHandle) {
        if (!Notice.isDefault(context) || !Notice.isKnownSim(context, account, true)) return
        runCatching {
            val tm = manager(context, account) ?: return
            // Config not yet loaded is not proof the carrier no longer supports VVM.
            if (identifiedConfig(tm) == null) return
            val profile = profile(context, account, tm)
            if (profile == null) {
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
                .setClientPrefix(profile.prefix).build())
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

    @Synchronized
    fun remove(context: Context, account: PhoneAccountHandle) {
        if (!Notice.isOwnSimIdentity(account)) return
        val tag = Notice.tag(account)
        prefs(context).edit().remove("$tag.vvm").remove("$tag.mwi").remove("$tag.registered").apply()
        Notice.publish(context, account, 0, false, false, null, false)
    }

    /** Called before the original publisher; null means active VVM state supersedes redundant MWI. */
    @Synchronized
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

    /** Only called after the real service's account, role, profile and SMS gates.
     * Debug emulator uses synthetic data locally to test this same state/notification path.
     */
    @Synchronized
    internal fun handleValidatedFields(context: Context, account: PhoneAccountHandle, exactVvm3: Boolean,
                                       event: String?, trigger: String?, syncCount: String?,
                                       syncCountPresent: Boolean, mailboxCount: String?, enrolled: Boolean = false) {
        val tag = Notice.tag(account)
        val state = prefs(context)
        val oldVvm = state.getInt("$tag.vvm", 0)
        val parsed = classifyAndCount(context, event, trigger, syncCount, mailboxCount)
        val count = parsed ?: if (LegacyVvmPolicy.missingMbuClear(exactVvm3, event, trigger,
                syncCountPresent || syncCount != null, oldVvm)) {
            record(context, Event.VVM_MBU_MISSING_COMPAT_CLEAR)
            0
        } else {
            if (exactVvm3 && event == "SYNC" && trigger == "MBU" && !syncCountPresent && syncCount == null)
                record(context, Event.VVM_MBU_MISSING_RETAIN)
            record(context, Event.VVM_SMS_IGNORED)
            return
        }
        // Approved visual mailboxes reconcile clearing from a complete current snapshot.
        // Unapproved carriers keep the proven legacy missing-MBU compatibility behavior.
        if (enrolled && count == 0) return
        val mwi = state.getInt("$tag.mwi", 0)
        val merged = LegacyVvmPolicy.merge(mwi, count)
        val previous = LegacyVvmPolicy.merge(mwi, oldVvm)
        state.edit().putBoolean("$tag.registered", true).putInt("$tag.vvm", count).apply()
        record(context, if (count == 0) Event.VVM_COUNT_ZERO else Event.VVM_COUNT_POSITIVE)
        if (merged == previous) {
            // A fresh NM can be real even at the same persisted count after app replacement
            // removed the system notification. Keep duplicates and user dismissals suppressed.
            val restore = LegacyVvmPolicy.restoreUnchanged(event, trigger, count, merged, true) &&
                Notice.missingUndismissedNotice(context, account)
            if (!restore) {
                record(context, if (count == 0 && mwi != 0) Event.VVM_CLEAR_MWI_RETAINS_ALERT else Event.VVM_STATE_UNCHANGED)
                return
            }
            record(context, Event.VVM_NM_RESTORED_MISSING_ALERT)
        }
        Notice.publish(context, account, merged, false, merged != 0 && Notice.persistent(context, account),
            null, false, visualInbox = enrolled)
    }

    /** Only called by the generation-checked approved mailbox worker. */
    @Synchronized
    fun applyMailboxSnapshot(context: Context, account: PhoneAccountHandle, unread: Int) {
        if (unread !in 0..com.shomer.phone.vvm.VvmMailboxPolicy.MAX_MESSAGES ||
            !Notice.isDefault(context) || !Notice.isKnownSim(context, account, true) ||
            com.shomer.phone.vvm.MailboxEnrollment.manager(context, account) == null) return
        applyValidatedMailboxSnapshot(context, account, unread)
    }

    /** Shared commit path, after the actual worker validates scope/role/SIM. */
    @Synchronized
    internal fun applyValidatedMailboxSnapshot(context: Context, account: PhoneAccountHandle, unread: Int) {
        if (unread !in 0..com.shomer.phone.vvm.VvmMailboxPolicy.MAX_MESSAGES) return
        val tag = Notice.tag(account)
        val state = prefs(context)
        val mwi = state.getInt("$tag.mwi", 0)
        val before = LegacyVvmPolicy.merge(mwi, state.getInt("$tag.vvm", 0))
        val count = unread // actual verified unread count, not a carrier overflow indicator
        val merged = LegacyVvmPolicy.merge(mwi, count)
        state.edit().putBoolean("$tag.registered", true).putInt("$tag.vvm", count).apply()
        if (before == merged && merged != 0 && !Notice.missingUndismissedNotice(context, account)) return
        Notice.publish(context, account, merged, before != 0 && (before < 0 || merged <= before),
            merged != 0 && Notice.persistent(context, account), null, false, visualInbox = true)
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
            if (sms.prefix == "MBOXUPDATE" && profile.prefix != "//VZWVVM") {
                record(context, Event.VVM_SMS_PROFILE_MISMATCH); return
            }
            val fields = sms.fields ?: run { record(context, Event.VVM_SMS_FIELDS_MISSING); return }
            val trigger = fields.getString("ev")
            val syncCount = fields.getString("c")
            val mailboxCount = fields.getString("m")
            val grammar = LegacyVvmPolicy.grammar(sms.prefix, trigger)
            val countShape = LegacyVvmPolicy.countShape(grammar, syncCount, mailboxCount)
            val mailboxEvent = profile.exactVvm3 &&
                (grammar == LegacyVvmPolicy.Grammar.SYNC_NM && countShape == LegacyVvmPolicy.CountShape.VALID ||
                 grammar == LegacyVvmPolicy.Grammar.SYNC_MBU && countShape != LegacyVvmPolicy.CountShape.INVALID ||
                 grammar == LegacyVvmPolicy.Grammar.MBOXUPDATE && countShape == LegacyVvmPolicy.CountShape.VALID)
            // Invalidate an older in-flight snapshot BEFORE publishing a newer carrier event.
            fun publish(enrolled: Boolean) = handleValidatedFields(context, account, profile.exactVvm3,
                sms.prefix, trigger, syncCount, fields.containsKey("c"), mailboxCount, enrolled)
            if (mailboxEvent) com.shomer.phone.vvm.MailboxSync.carrierSignal(context, account, ::publish)
            else publish(false)
        }.onFailure { record(context, Event.VVM_SMS_ERROR) }
    }
}
