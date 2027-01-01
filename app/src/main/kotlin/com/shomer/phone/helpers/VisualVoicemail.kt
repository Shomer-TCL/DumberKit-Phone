package com.shomer.phone.helpers

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.VoicemailContract
import android.telecom.PhoneAccount
import android.telecom.TelecomManager
import com.shomer.phone.R

/**
 * Reads Android's voicemail provider. A separate provisioned carrier mailbox client must populate the provider.
 * An empty or unavailable provider by itself is not evidence that the carrier cannot support visual voicemail.
 */
object VisualVoicemail {
    data class Voicemail(
        val id: Long,
        val number: String,
        val date: Long,
        val durationSeconds: Long,
        val isRead: Boolean,
        val hasContent: Boolean,
        val transcription: String,
        val sourcePackage: String,
        internal val identity: ProviderVoicemailIdentity
    ) {
        val uri: Uri get() = ContentUris.withAppendedId(VoicemailContract.Voicemails.CONTENT_URI, id)
        fun uriFor(context: Context): Uri = if (sourcePackage == context.packageName)
            ContentUris.withAppendedId(VoicemailContract.Voicemails.buildSourceUri(context.packageName), id) else uri
    }

    fun list(context: Context): List<Voicemail> = load(context).getOrDefault(emptyList())

    /** Distinguishes an inaccessible provider from a successfully loaded empty list. */
    internal fun load(context: Context): Result<List<Voicemail>> = runCatching {
        val columns = arrayOf(
            VoicemailContract.Voicemails._ID,
            VoicemailContract.Voicemails.NUMBER,
            VoicemailContract.Voicemails.DATE,
            VoicemailContract.Voicemails.DURATION,
            VoicemailContract.Voicemails.IS_READ,
            VoicemailContract.Voicemails.HAS_CONTENT,
            VoicemailContract.Voicemails.TRANSCRIPTION,
            VoicemailContract.Voicemails.SOURCE_PACKAGE,
            VoicemailContract.Voicemails.SOURCE_DATA,
            VoicemailContract.Voicemails.PHONE_ACCOUNT_COMPONENT_NAME,
            VoicemailContract.Voicemails.PHONE_ACCOUNT_ID
        )
        val activeScopes: Set<Triple<String?, String?, String?>> = com.shomer.phone.vvm.MailboxEnrollment.eligibleAccounts(context).mapNotNull { a ->
            com.shomer.phone.vvm.MailboxEnrollment.scope(context, a)?.let { Triple(a.componentName.flattenToString(), a.id, it) }
        }.toSet()
        val result = ArrayList<Voicemail>()
        fun query(uri: Uri) = context.contentResolver.query(uri, columns,
            "${VoicemailContract.Voicemails.DELETED} = 0", null, "${VoicemailContract.Voicemails.DATE} DESC")
        val cursor = try { query(VoicemailContract.Voicemails.CONTENT_URI) }
            catch (_: SecurityException) { query(VoicemailContract.Voicemails.buildSourceUri(context.packageName)) }
        checkNotNull(cursor).use { cursor ->
                while (result.size < 500 && cursor.moveToNext()) {
                    if (cursor.getString(7) == context.packageName && cursor.getString(8)?.startsWith("shomer-vvm3:") == true &&
                        Triple(cursor.getString(9), cursor.getString(10), com.shomer.phone.vvm.VvmMailboxPolicy.sourceScope(cursor.getString(8))) !in activeScopes) continue
                    result.add(
                        Voicemail(
                            id = cursor.getLong(0),
                            number = cursor.getString(1) ?: "",
                            date = cursor.getLong(2),
                            durationSeconds = cursor.getLong(3),
                            isRead = cursor.getInt(4) == 1,
                            hasContent = cursor.getInt(5) == 1,
                            transcription = cursor.getString(6) ?: "",
                            sourcePackage = cursor.getString(7) ?: "",
                            identity = ProviderVoicemailIdentity(cursor.getLong(2), cursor.getString(1),
                                cursor.getString(7), cursor.getString(8), cursor.getString(9), cursor.getString(10))
                        )
                    )
                }
            }
        result
    }

    /** Whether a visual voicemail service has set itself up on this phone (says nothing about each carrier's plan). */
    fun isServiceActive(context: Context): Boolean {
        return try {
            context.contentResolver.query(
                VoicemailContract.Status.CONTENT_URI,
                arrayOf(VoicemailContract.Status.CONFIGURATION_STATE),
                null, null, null
            )?.use { cursor ->
                var active = false
                while (cursor.moveToNext()) {
                    if (cursor.getInt(0) == VoicemailContract.Status.CONFIGURATION_STATE_OK) {
                        active = true
                    }
                }
                active
            } ?: false
        } catch (e: Exception) {
            false
        }
    }

    fun describe(context: Context): String {
        val all = list(context)
        return when {
            all.isNotEmpty() -> context.getString(R.string.port_voicemail_count, all.size, all.count { !it.isRead })
            isServiceActive(context) -> context.getString(R.string.port_voicemail_empty)
            else -> context.getString(R.string.port_voicemail_not_offered)
        }
    }

    private fun hasExactIdentity(context: Context, voicemail: Voicemail): Boolean =
        voicemail.identity.selection().let { match ->
            context.contentResolver.query(voicemail.uriFor(context),
                arrayOf(VoicemailContract.Voicemails._ID), match.clause, match.arguments, null)?.use {
                it.moveToFirst() && it.getLong(0) == voicemail.id
            } == true
        }

    // Carrier-owned rows use exact queued remote operations, never provider-only writes.
    internal fun isMailboxOwned(context: Context, voicemail: Voicemail): Boolean =
        voicemail.sourcePackage == context.packageName && voicemail.identity.sourceData?.startsWith("shomer-vvm3:") == true

    private fun accountFor(context: Context, voicemail: Voicemail): android.telecom.PhoneAccountHandle? =
        com.shomer.phone.vvm.MailboxEnrollment.eligibleAccounts(context).singleOrNull {
            it.id == voicemail.identity.accountId && it.componentName.flattenToString() == voicemail.identity.accountComponent &&
                com.shomer.phone.vvm.VvmMailboxPolicy.sourceScope(voicemail.identity.sourceData)?.let { scope ->
                    scope == com.shomer.phone.vvm.MailboxEnrollment.scope(context, it)
                } == true
        }

    internal fun canStillPlay(context: Context, voicemail: Voicemail): Boolean = runCatching {
        hasExactIdentity(context, voicemail) && (!isMailboxOwned(context, voicemail) || accountFor(context, voicemail) != null)
    }.getOrDefault(false)

    fun pending(context: Context, voicemail: Voicemail): Boolean = isMailboxOwned(context, voicemail) &&
        voicemail.identity.sourceData?.let { com.shomer.phone.vvm.MailboxMutationJournal.pending(context, it) } == true

    fun markRead(context: Context, voicemail: Voicemail): Boolean = runCatching {
        if (isMailboxOwned(context, voicemail)) {
            val account = accountFor(context, voicemail) ?: return false
            val key = com.shomer.phone.vvm.VvmMailboxPolicy.MessageKey.parse(voicemail.identity.sourceData) ?: return false
            if (!hasExactIdentity(context, voicemail)) return false
            return com.shomer.phone.vvm.MailboxProvider.mutate(context, account, voicemail.id, key,
                com.shomer.phone.vvm.MailboxMutationJournal.Action.READ)
        }
        val match = voicemail.identity.selection()
        val values = ContentValues().apply { put(VoicemailContract.Voicemails.IS_READ, 1) }
        context.contentResolver.update(voicemail.uriFor(context), values, match.clause, match.arguments) == 1
    }.getOrDefault(false)

    fun hasAudio(context: Context, voicemail: Voicemail): Boolean = runCatching {
        val match = voicemail.identity.selection()
        context.contentResolver.query(voicemail.uriFor(context), arrayOf(VoicemailContract.Voicemails.HAS_CONTENT),
            match.clause, match.arguments, null)?.use { it.moveToFirst() && it.getInt(0) == 1 } == true
    }.getOrDefault(false)

    fun pinAudio(context: Context, voicemail: Voicemail): java.io.Closeable =
        if (isMailboxOwned(context, voicemail) && voicemail.identity.sourceData != null)
            com.shomer.phone.vvm.MailboxProvider.pinAudio(context, voicemail.id, voicemail.identity.sourceData)
        else java.io.Closeable {}

    fun accountMatches(voicemail: Voicemail, account: android.telecom.PhoneAccountHandle): Boolean =
        voicemail.identity.accountId == account.id && voicemail.identity.accountComponent == account.componentName.flattenToString()

    fun markUnread(context: Context, voicemail: Voicemail): Boolean = runCatching {
        if (isMailboxOwned(context, voicemail)) {
            val account = accountFor(context, voicemail) ?: return false
            val key = com.shomer.phone.vvm.VvmMailboxPolicy.MessageKey.parse(voicemail.identity.sourceData) ?: return false
            if (!hasExactIdentity(context, voicemail)) return false
            return com.shomer.phone.vvm.MailboxProvider.mutate(context, account, voicemail.id, key,
                com.shomer.phone.vvm.MailboxMutationJournal.Action.UNREAD)
        }
        val match = voicemail.identity.selection()
        val values = ContentValues().apply { put(VoicemailContract.Voicemails.IS_READ, 0) }
        context.contentResolver.update(voicemail.uriFor(context), values, match.clause, match.arguments) == 1
    }.getOrDefault(false)

    fun delete(context: Context, voicemail: Voicemail): Boolean = runCatching {
        if (isMailboxOwned(context, voicemail)) {
            val account = accountFor(context, voicemail) ?: return false
            val key = com.shomer.phone.vvm.VvmMailboxPolicy.MessageKey.parse(voicemail.identity.sourceData) ?: return false
            if (!hasExactIdentity(context, voicemail)) return false
            return com.shomer.phone.vvm.MailboxProvider.mutate(context, account, voicemail.id, key,
                com.shomer.phone.vvm.MailboxMutationJournal.Action.DELETE)
        }
        val match = voicemail.identity.selection()
        context.contentResolver.delete(voicemail.uriFor(context), match.clause, match.arguments) == 1
    }.getOrDefault(false)

    /** Target only the recorded voicemail source; no unscoped broadcast on missing source. */
    fun requestDownload(context: Context, voicemail: Voicemail): Boolean = runCatching {
        if (voicemail.sourcePackage.isBlank() || !hasExactIdentity(context, voicemail)) return false
        if (isMailboxOwned(context, voicemail)) {
            val account = accountFor(context, voicemail) ?: return false
            val key = com.shomer.phone.vvm.VvmMailboxPolicy.MessageKey.parse(voicemail.identity.sourceData) ?: return false
            return com.shomer.phone.vvm.MailboxProvider.download(context, account, voicemail.id, key)
        }
        context.sendBroadcast(Intent(VoicemailContract.ACTION_FETCH_VOICEMAIL, voicemail.uriFor(context))
            .setPackage(voicemail.sourcePackage))
        true
    }.getOrDefault(false)

    /** Dials the voicemail number of the SIM (the same as holding 1). */
    fun callVoicemail(context: Context, account: android.telecom.PhoneAccountHandle? = null): Boolean {
        if (context.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) return false
        return try {
            val telecomManager = context.getSystemService(TelecomManager::class.java)
            telecomManager.placeCall(Uri.fromParts(PhoneAccount.SCHEME_VOICEMAIL, "", null), Bundle().apply {
                if (account != null) putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, account)
            })
            true
        } catch (e: Exception) {
            false
        }
    }
}
