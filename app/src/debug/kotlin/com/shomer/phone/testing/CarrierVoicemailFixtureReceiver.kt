package com.shomer.phone.testing

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telecom.PhoneAccountHandle
import android.telephony.TelephonyManager
import com.shomer.phone.helpers.CarrierVoicemailNotifier as Notice
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics as Diag
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics.Event
import com.shomer.phone.helpers.CarrierVoicemailPolicy
import com.shomer.phone.helpers.LegacyVvm
import com.shomer.phone.receivers.CarrierVoicemailReceiver

/** Debug, disposable emulator fixture only. Synthetic events enter the internal publisher directly.
 * It never spoofs Android's carrier broadcast or sends the content/calling PendingIntent. */
class CarrierVoicemailFixtureReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            check(context.packageName.endsWith(".debug") && Build.VERSION.SDK_INT == 30 &&
                (Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish" || Build.FINGERPRINT.contains("generic")))
            val cmd = intent.getStringExtra("scenario") ?: error("missing scenario")
            val account = PhoneAccountHandle(ComponentName("com.android.phone",
                "com.android.services.telephony.TelephonyConnectionService"), "fixture-sim-1")
            val second = PhoneAccountHandle(account.componentName, "fixture-sim-2")
            val manager = context.getSystemService(NotificationManager::class.java)!!
            fun notice(sim: PhoneAccountHandle) = manager.activeNotifications.firstOrNull {
                it.id == Notice.NOTIFICATION_ID && it.tag == Notice.tag(sim)
            }
            fun title(sim: PhoneAccountHandle) =
                notice(sim)?.notification?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            fun event(sim: PhoneAccountHandle, count: Int, refresh: Boolean = false, persistent: Boolean = false) =
                Notice.publish(context, sim, CarrierVoicemailPolicy.displayCount(count), refresh, persistent, null, false)
            when (cmd) {
                "reset" -> {
                    check(Notice.isDefault(context))
                    Diag.resetForFixture(context)
                    Notice.cancelOwn(context)
                    manager.deleteNotificationChannel(Notice.CHANNEL_ID)
                    // Wrong package-created operation is rejected, and unregistered account does not pass the real receiver.
                    val badAction = PendingIntent.getBroadcast(context, 77, Intent(context, CarrierVoicemailFixtureReceiver::class.java),
                        PendingIntent.FLAG_IMMUTABLE)
                    check(Notice.trustedAction(context, badAction) == null)
                    check(!Notice.isKnownSim(context, account))
                    // Direct in-process call, not a broadcast: receiver must reject the unregistered test account.
                    CarrierVoicemailReceiver().onReceive(context, Intent(TelephonyManager.ACTION_SHOW_VOICEMAIL_NOTIFICATION)
                        .putExtra(TelephonyManager.EXTRA_PHONE_ACCOUNT_HANDLE, account)
                        .putExtra(TelephonyManager.EXTRA_NOTIFICATION_COUNT, 3))
                    check(notice(account) == null)
                    check(Diag.count(context, Event.RECEIVER_ARRIVED) == 1)
                    check(Diag.count(context, Event.ACCOUNT_NOT_REGISTERED) == 1)
                }
                "vvm_reason_categories" -> {
                    val privateValue = "fixture-raw-secret-field"
                    check(LegacyVvm.classifyAndCount(context, "SYNC", "NM", "2", null) == 2)
                    check(LegacyVvm.classifyAndCount(context, "SYNC", "MBU", "0", null) == 0)
                    check(LegacyVvm.classifyAndCount(context, "SYNC", "MBU", null, null) == null)
                    check(LegacyVvm.classifyAndCount(context, "SYNC", "MBU", privateValue, null) == null)
                    check(LegacyVvm.classifyAndCount(context, "MBOXUPDATE", null, null, "0") == 0)
                    check(LegacyVvm.classifyAndCount(context, "STATUS", privateValue, "0", "0") == null)
                    check(LegacyVvm.classifyAndCount(context, "UNRECOGNIZED", privateValue, "0", "0") == null)
                    check(LegacyVvm.classifyAndCount(context, privateValue, privateValue, privateValue, privateValue) == null)
                    check(!Diag.evidence(context).contains(privateValue))
                    check(Diag.count(context, Event.VVM_GRAMMAR_SYNC_NM) == 1)
                    check(Diag.count(context, Event.VVM_GRAMMAR_SYNC_MBU) == 3)
                    check(Diag.count(context, Event.VVM_GRAMMAR_MBOXUPDATE) == 1)
                    check(Diag.count(context, Event.VVM_GRAMMAR_STATUS) == 1)
                    check(Diag.count(context, Event.VVM_GRAMMAR_UNRECOGNIZED) == 1)
                    check(Diag.count(context, Event.VVM_GRAMMAR_OTHER) == 1)
                    check(Diag.count(context, Event.VVM_COUNT_MISSING) == 1)
                    check(Diag.count(context, Event.VVM_COUNT_INVALID) == 1)
                }
                "mailbox_native_identity" -> {
                    val provider = context.contentResolver
                    // Source URI only; create two disposable rows in this wiped emulator.
                    val source = android.provider.VoicemailContract.Voicemails.buildSourceUri(context.packageName)
                    fun insert(uid: String): android.net.Uri {
                        val values = android.content.ContentValues().apply {
                            put(android.provider.VoicemailContract.Voicemails.SOURCE_PACKAGE, context.packageName)
                            put(android.provider.VoicemailContract.Voicemails.SOURCE_DATA, uid)
                            put(android.provider.VoicemailContract.Voicemails.NUMBER, "5550123")
                            put(android.provider.VoicemailContract.Voicemails.DATE, 1000L)
                            put(android.provider.VoicemailContract.Voicemails.DURATION, 1L)
                            put(android.provider.VoicemailContract.Voicemails.IS_READ, 0)
                            put(android.provider.VoicemailContract.Voicemails.PHONE_ACCOUNT_COMPONENT_NAME, account.componentName.flattenToString())
                            put(android.provider.VoicemailContract.Voicemails.PHONE_ACCOUNT_ID, account.id)
                        }
                        return checkNotNull(provider.insert(source, values))
                    }
                    val first = insert("fixture-identity-one")
                    val secondRow = insert("fixture-identity-two")
                    try {
                        val firstId = android.content.ContentUris.parseId(first)
                        val secondId = android.content.ContentUris.parseId(secondRow)
                        fun read(id: Long) = com.shomer.phone.helpers.VisualVoicemail.load(context).getOrThrow().single { it.id == id }
                        val stale = read(firstId)
                        check(provider.update(first, android.content.ContentValues().apply {
                            put(android.provider.VoicemailContract.Voicemails.SOURCE_DATA, "fixture-identity-changed")
                        }, null, null) == 1)
                        check(!com.shomer.phone.helpers.VisualVoicemail.markRead(context, stale))
                        check(!com.shomer.phone.helpers.VisualVoicemail.delete(context, stale))
                        check(com.shomer.phone.helpers.VisualVoicemail.markRead(context, read(firstId)))
                        check(read(firstId).isRead && !read(secondId).isRead)
                        check(!com.shomer.phone.helpers.VisualVoicemail.markUnread(context, stale))
                        check(com.shomer.phone.helpers.VisualVoicemail.markUnread(context, read(firstId)))
                        check(!read(firstId).isRead && !read(secondId).isRead)
                        check(com.shomer.phone.helpers.VisualVoicemail.delete(context, read(firstId)))
                        check(!read(secondId).isRead)
                    } finally {
                        provider.delete(first, null, null)
                        provider.delete(secondRow, null, null)
                    }
                    val scope = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                    val otherScope = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
                    val key = com.shomer.phone.vvm.VvmMailboxPolicy.MessageKey(42, 12)
                    val journal = com.shomer.phone.vvm.MailboxMutationJournal
                    val readAction = com.shomer.phone.vvm.MailboxMutationJournal.Action.READ
                    val deleteAction = com.shomer.phone.vvm.MailboxMutationJournal.Action.DELETE
                    check(journal.stage(context, scope, key, deleteAction))
                    check(!journal.stage(context, scope, key, readAction))
                    check(!journal.complete(context, scope, key, readAction))
                    check(journal.pending(context, key.sourceData(scope)))
                    check(journal.stage(context, otherScope, key, readAction))
                    check(journal.pendingReads(context, scope).isEmpty())
                    check(journal.pendingReads(context, otherScope) == setOf(key))
                    check(!journal.stage(context, scope, key, com.shomer.phone.vvm.MailboxMutationJournal.Action.UNREAD))
                    journal.retireAbsent(context, otherScope, setOf(key))
                    check(journal.pending(context, key.sourceData(otherScope)))
                    journal.revoke(context, setOf(scope))
                    check(!journal.pending(context, key.sourceData(scope)))
                    check(journal.pending(context, key.sourceData(otherScope)))
                    check(journal.complete(context, otherScope, key, readAction))
                    check(!journal.pending(context, key.sourceData(otherScope)))
                    // No carrier or network; only fixed synthetic categories.
                    Diag.record(context, Event.MAILBOX_STATUS_UNVERIFIED_SERVER)
                    Diag.record(context, Event.MAILBOX_MUTATION_PENDING)
                    Diag.record(context, Event.MAILBOX_MUTATION_CONFIRMED)
                    check(!Diag.evidence(context).contains("fixture-identity"))
                }
                "vvm_sources" -> {
                    val services = context.packageManager.queryIntentServices(
                        Intent("android.telephony.VisualVoicemailService").setPackage(context.packageName), 0)
                    check(services.size == 1) { "expected exactly one VVM service: ${services.size}" }
                    val service = services.single().serviceInfo
                    val sync = context.packageManager.getServiceInfo(ComponentName(context, com.shomer.phone.vvm.MailboxSyncJob::class.java), 0)
                    check(!sync.exported && sync.permission == "android.permission.BIND_JOB_SERVICE")
                    check(service.exported && service.permission == "android.permission.BIND_VISUAL_VOICEMAIL_SERVICE") {
                        "VVM service must require BIND_VISUAL_VOICEMAIL_SERVICE"
                    }
                    val state = context.getSharedPreferences("legacy_carrier_vvm", Context.MODE_PRIVATE)
                    val tag = Notice.tag(account)
                    val otherTag = Notice.tag(second)
                    state.edit().putBoolean("$tag.registered", true).putInt("$tag.vvm", 3)
                        .putBoolean("$otherTag.registered", true).putInt("$otherTag.vvm", 0).apply()
                    event(account, 3)
                }
                "vvm_mwi" -> {
                    check(title(account) == "3 new voicemails") { "initial VVM notice absent" }
                    check(LegacyVvm.effectiveMwi(context, account, 0) == null) { "MWI zero cleared VVM" }
                    check(LegacyVvm.effectiveMwi(context, second, 0) == 0) { "second SIM zero was changed" }
                    check(LegacyVvm.effectiveMwi(context, second, 2) == 2) { "second SIM positive was changed" }
                    event(second, 2)
                }
                "vvm_remove" -> {
                    check(title(account) == "3 new voicemails") { "first SIM VVM lost" }
                    check(title(second) == "2 new voicemails") { "second SIM MWI lost" }
                    LegacyVvm.remove(context, account)
                }
                "vvm_isolation" -> {
                    check(notice(account) == null) { "removed SIM retains notification" }
                    check(title(second) == "2 new voicemails") { "removing first SIM changed second" }
                    LegacyVvm.remove(context, second)
                }
                "vvm_cleared" -> {
                    check(notice(second) == null) { "second removed SIM retains notification" }
                }
                "vvm_compat_single" -> {
                    check(notice(account) == null)
                    // A persisted positive indication but its system card is missing after upgrade.
                    context.getSharedPreferences("legacy_carrier_vvm", Context.MODE_PRIVATE).edit()
                        .putInt(Notice.tag(account) + ".vvm", 1).apply()
                    LegacyVvm.handleValidatedFields(context, account, true, "SYNC", "NM", "1", true, null)
                }
                "vvm_compat_duplicate" -> {
                    check(title(account) == "New voicemail") { "fresh NM did not restore missing alert" }
                    val posted = Diag.count(context, Event.PUBLISH_RETURNED)
                    LegacyVvm.handleValidatedFields(context, account, true, "SYNC", "NM", "1", true, null)
                    check(Diag.count(context, Event.PUBLISH_RETURNED) == posted) { "active same-count NM duplicated" }
                }
                "vvm_compat_reject" -> {
                    LegacyVvm.handleValidatedFields(context, account, true, "SYNC", "MBU", "", true, null)
                    LegacyVvm.handleValidatedFields(context, account, true, "SYNC", "NM", null, false, null)
                    LegacyVvm.handleValidatedFields(context, account, false, "SYNC", "MBU", null, false, null)
                    LegacyVvm.handleValidatedFields(context, account, true, "STATUS", "MBU", null, false, null)
                    check(title(account) == "New voicemail") { "unproven clear changed alert" }
                    check(context.getSharedPreferences("legacy_carrier_vvm", Context.MODE_PRIVATE)
                        .getInt(Notice.tag(account) + ".vvm", 0) == 1)
                }
                "vvm_compat_clear" -> {
                    check(title(account) == "New voicemail")
                    LegacyVvm.handleValidatedFields(context, account, true, "SYNC", "MBU", null, false, null)
                    check(context.getSharedPreferences("legacy_carrier_vvm", Context.MODE_PRIVATE)
                        .getInt(Notice.tag(account) + ".vvm", 1) == 0)
                }
                "vvm_compat_multi" -> {
                    check(notice(account) == null) { "single VVM3 missing-count MBU did not clear" }
                    LegacyVvm.handleValidatedFields(context, account, true, "SYNC", "NM", "2", true, null)
                }
                "vvm_compat_multi_retain" -> {
                    check(title(account) == "2 new voicemails")
                    LegacyVvm.handleValidatedFields(context, account, true, "SYNC", "MBU", null, false, null)
                    check(title(account) == "2 new voicemails") { "uncertain multiple count was hidden" }
                    check(context.getSharedPreferences("legacy_carrier_vvm", Context.MODE_PRIVATE)
                        .getInt(Notice.tag(account) + ".vvm", 0) == 2)
                    LegacyVvm.handleValidatedFields(context, account, true, "SYNC", "MBU", "0", true, null)
                }
                "vvm_compat_mwi" -> {
                    check(notice(account) == null) { "explicit MBU zero did not clear multiple count" }
                    val state = context.getSharedPreferences("legacy_carrier_vvm", Context.MODE_PRIVATE)
                    val tag = Notice.tag(account)
                    state.edit().putInt("$tag.vvm", 1).putInt("$tag.mwi", 3).apply()
                    event(account, 3)
                    LegacyVvm.handleValidatedFields(context, account, true, "SYNC", "MBU", null, false, null)
                    check(state.getInt("$tag.vvm", 1) == 0 && state.getInt("$tag.mwi", 0) == 3)
                }
                "vvm_compat_mwi_retained" -> {
                    check(title(account) == "3 new voicemails") { "compatibility clear erased genuine MWI" }
                    LegacyVvm.remove(context, account)
                }
                "vvm_restore_dismiss_setup" -> {
                    check(notice(account) == null)
                    LegacyVvm.handleValidatedFields(context, account, true, "SYNC", "NM", "1", true, null)
                }
                "vvm_restore_dismiss" -> {
                    check(title(account) == "New voicemail")
                    notice(account)?.notification?.deleteIntent?.send() ?: error("missing delete intent")
                    manager.cancel(Notice.tag(account), Notice.NOTIFICATION_ID)
                }
                "vvm_restore_dismissed" -> {
                    check(notice(account) == null)
                    val posted = Diag.count(context, Event.PUBLISH_RETURNED)
                    LegacyVvm.handleValidatedFields(context, account, true, "SYNC", "NM", "1", true, null)
                    check(Diag.count(context, Event.PUBLISH_RETURNED) == posted) { "same count restored explicit dismissal" }
                    LegacyVvm.remove(context, account)
                }
                "vvm_enrolled_signal" -> {
                    LegacyVvm.handleValidatedFields(context, account, true, "SYNC", "NM", "2", true, null, enrolled = true)
                    LegacyVvm.handleValidatedFields(context, second, true, "SYNC", "NM", "1", true, null)
                }
                "vvm_enrolled_retains" -> {
                    check(title(account) == "2 new voicemails" && title(second) == "New voicemail")
                    LegacyVvm.handleValidatedFields(context, account, true, "SYNC", "MBU", "0", true, null, enrolled = true)
                    check(title(account) == "2 new voicemails") { "carrier MBU cleared before verified snapshot" }
                    LegacyVvm.applyValidatedMailboxSnapshot(context, account, 1)
                }
                "vvm_enrolled_clears" -> {
                    check(title(account) == "New voicemail" && title(second) == "New voicemail")
                    LegacyVvm.applyValidatedMailboxSnapshot(context, account, 0)
                }
                "vvm_enrolled_isolated" -> {
                    check(notice(account) == null && title(second) == "New voicemail")
                    LegacyVvm.remove(context, second)
                }
                "post" -> { check(Notice.isDefault(context)); event(account, -1); event(second, 4) }
                "assert_post" -> {
                    check(title(account) == "New voicemail" && notice(account)?.notification?.number == 0)
                    check(title(second) == "4 new voicemails" && notice(second)?.notification?.number == 4)
                    check(notice(account)?.isClearable == true && notice(second)?.isClearable == true)
                    val channel = manager.getNotificationChannel(Notice.CHANNEL_ID)
                    check(channel != null && !channel.canShowBadge() && channel.importance == NotificationManager.IMPORTANCE_DEFAULT)
                    // New carrier event should replace only this account; remember the old delete action for stale test.
                    previousDelete = notice(account)?.notification?.deleteIntent
                    check(previousDelete != null)
                    event(account, 2)
                }
                "stale" -> {
                    check(title(account) == "2 new voicemails")
                    previousDelete?.send() ?: error("missing stale delete fixture")
                }
                "dismiss" -> {
                    check(title(second) == "4 new voicemails")
                    // This refresh proves the stale delete did not mark the current card dismissed.
                    event(account, 2, true)
                    check(title(account) == "2 new voicemails")
                    // Simulate a genuine dismissal using the notification's actual private PendingIntent.
                    notice(account)?.notification?.deleteIntent?.send() ?: error("missing delete intent")
                    manager.cancel(Notice.tag(account), Notice.NOTIFICATION_ID)
                }
                "refresh" -> { event(account, 2, true); event(second, 0) }
                "assert_refresh" -> {
                    check(notice(account) == null && notice(second) == null)
                    event(account, 3, persistent = true)
                }
                "persistent" -> {
                    check(title(account) == "3 new voicemails" && notice(account)?.isClearable == false)
                    event(account, 0)
                }
                "overflow" -> { check(notice(account) == null); event(account, 255); event(second, 254) }
                "assert_overflow" -> {
                    check(title(account) == "New voicemail" && notice(account)?.notification?.number == 0)
                    check(title(second) == "254 new voicemails" && notice(second)?.notification?.number == 254)
                    event(account, 0); event(second, 0)
                }
                "clear" -> {
                    check(notice(account) == null && notice(second) == null)
                    check(Diag.count(context, Event.PUBLISH_RETURNED) > 0)
                    check(Diag.count(context, Event.PUBLISH_CLEAR) > 0)
                    check(Diag.count(context, Event.PUBLISH_IGNORED) > 0)
                    check(Diag.history(context).size <= Diag.MAX_HISTORY)
                    check(!Diag.evidence(context).contains("fixture-sim"))
                    Notice.cancelOwn(context)
                }
                else -> error("unknown scenario")
            }
            resultData = "PASS $cmd carrier voicemail fixture"
            resultCode = 1
        } catch (e: Throwable) {
            resultData = "FAILED: ${e.javaClass.simpleName}: ${e.message}"
            resultCode = 0
        }
    }

    companion object {
        private var previousDelete: PendingIntent? = null
    }
}
