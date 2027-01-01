package com.shomer.phone.vvm

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.VoicemailContract
import android.telecom.PhoneAccountHandle
import java.io.IOException
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics as Diag
import com.shomer.phone.helpers.CarrierVoicemailDiagnostics.Event

/** Source-scoped cache; remote mutations only via durable exact selected operation. */
internal object MailboxProvider {
    private val columns = arrayOf(VoicemailContract.Voicemails._ID, VoicemailContract.Voicemails.DIRTY,
        VoicemailContract.Voicemails.IS_READ)
    private fun selection() = "${VoicemailContract.Voicemails.SOURCE_PACKAGE} = ? AND " +
        "${VoicemailContract.Voicemails.PHONE_ACCOUNT_COMPONENT_NAME} = ? AND " +
        "${VoicemailContract.Voicemails.PHONE_ACCOUNT_ID} = ? AND " +
        "${VoicemailContract.Voicemails.SOURCE_DATA} = ? AND ${VoicemailContract.Voicemails.DELETED} = 0"
    private fun args(c: Context, a: PhoneAccountHandle, key: VvmMailboxPolicy.MessageKey) =
        arrayOf(c.packageName, a.componentName.flattenToString(), a.id,
            key.sourceData(MailboxEnrollment.scope(c, a) ?: throw IOException("Mailbox not approved")))
    private fun sourceUri(c: Context) = VoicemailContract.Voicemails.buildSourceUri(c.packageName)
    private data class Row(val id: Long, val dirty: Boolean, val seen: Boolean)
    private fun row(c: Context, a: PhoneAccountHandle, key: VvmMailboxPolicy.MessageKey): Row? {
        val cursor = c.contentResolver.query(sourceUri(c), columns, selection(), args(c, a, key), null)
            ?: throw IOException("Voicemail provider unavailable")
        cursor.use {
            if (!it.moveToFirst()) return null
            val row = Row(it.getLong(0), it.getInt(1) != 0, it.getInt(2) != 0)
            if (it.moveToNext()) throw IOException("Ambiguous voicemail row")
            return row
        }
    }

    private data class CacheRow(val id: Long, val component: String?, val accountId: String?, val sourceData: String, val hasAudio: Boolean)
    private fun cacheRows(c: Context): List<CacheRow> {
        val result = ArrayList<CacheRow>()
        val projection = arrayOf(VoicemailContract.Voicemails._ID,
            VoicemailContract.Voicemails.PHONE_ACCOUNT_COMPONENT_NAME, VoicemailContract.Voicemails.PHONE_ACCOUNT_ID,
            VoicemailContract.Voicemails.SOURCE_DATA, VoicemailContract.Voicemails.HAS_CONTENT)
        val cursor = c.contentResolver.query(sourceUri(c), projection,
            "${VoicemailContract.Voicemails.SOURCE_PACKAGE} = ? AND ${VoicemailContract.Voicemails.DELETED} = 0",
            arrayOf(c.packageName), null) ?: throw IOException("Voicemail cache unavailable")
        cursor.use {
            while (it.moveToNext()) {
                val source = it.getString(3) ?: continue
                if (VvmMailboxPolicy.MessageKey.parse(source) == null) continue
                if (result.size >= 4096) throw IOException("Voicemail cache requires manual review")
                result.add(CacheRow(it.getLong(0), it.getString(1), it.getString(2), source, it.getInt(4) == 1))
            }
        }
        return result
    }

    private fun removeLocal(c: Context, row: CacheRow) {
        val component = row.component ?: return
        val account = row.accountId ?: return
        // These rows are our own downloaded cache, not server operations or other sources.
        c.contentResolver.delete(ContentUris.withAppendedId(sourceUri(c), row.id), selection(),
            arrayOf(c.packageName, component, account, row.sourceData))
    }

    @Synchronized
    fun purgeLocal(c: Context, revokedScopes: Set<String>, a: PhoneAccountHandle? = null) {
        for (row in cacheRows(c)) {
            if (VvmMailboxPolicy.sourceScope(row.sourceData) in revokedScopes &&
                (a == null || (row.component == a.componentName.flattenToString() && row.accountId == a.id)))
                removeLocal(c, row)
        }
    }

    /** Refresh only from a complete valid snapshot. Do not prune on partial/network failure. */
    @Synchronized
    fun refresh(c: Context, a: PhoneAccountHandle): Int {
        Diag.record(c, Event.MAILBOX_SYNC_ATTEMPTED)
        return try {
            refreshInternal(c, a).also {
                Diag.record(c, Event.MAILBOX_SYNC_OK)
                if (it == 0) Diag.record(c, Event.MAILBOX_SYNC_EMPTY)
            }
        } catch (e: Throwable) { Diag.record(c, Event.MAILBOX_SYNC_FAILED); throw e }
    }

    private fun refreshInternal(c: Context, a: PhoneAccountHandle): Int {
        val scope = MailboxEnrollment.scope(c, a) ?: throw IOException("Mailbox not approved")
        val snapshot = MailboxNetwork.withClient(c, a) { client ->
            val keys = client.keys()
            keys.toSet() to keys.mapNotNull(client::metadata)
        }
        val metadata = snapshot.second
        for (m in metadata) {
            if (MailboxEnrollment.scope(c, a) != scope) throw IOException("Mailbox no longer approved")
            val old = row(c, a, m.key)
            if (old == null) {
                val values = ContentValues().apply {
                    put(VoicemailContract.Voicemails.SOURCE_PACKAGE, c.packageName)
                    put(VoicemailContract.Voicemails.PHONE_ACCOUNT_COMPONENT_NAME, a.componentName.flattenToString())
                    put(VoicemailContract.Voicemails.PHONE_ACCOUNT_ID, a.id)
                    put(VoicemailContract.Voicemails.SOURCE_DATA, m.key.sourceData(scope))
                    put(VoicemailContract.Voicemails.DATE, m.dateMs)
                    put(VoicemailContract.Voicemails.NUMBER, m.number)
                    put(VoicemailContract.Voicemails.DURATION, m.durationSeconds)
                    put(VoicemailContract.Voicemails.IS_READ, if (m.seen) 1 else 0)
                    put(VoicemailContract.Voicemails.HAS_CONTENT, 0)
                    put(VoicemailContract.Voicemails.DIRTY, 0)
                }
                if (c.contentResolver.insert(sourceUri(c), values) == null) throw IOException("Provider insert failed")
            } else if (!old.dirty && old.seen != m.seen && !MailboxMutationJournal.pending(c, m.key.sourceData(scope))) {
                val v = ContentValues().apply {
                    put(VoicemailContract.Voicemails.IS_READ, if (m.seen) 1 else 0)
                    put(VoicemailContract.Voicemails.DIRTY, 0)
                }
                val uri = ContentUris.withAppendedId(sourceUri(c), old.id)
                c.contentResolver.update(uri, v, selection(), args(c, a, m.key))
            }
        }
        if (MailboxEnrollment.scope(c, a) != scope) throw IOException("Mailbox no longer approved")
        // Authoritative complete UID SEARCH: remove obsolete local cache rows only, never IMAP DELETE.
        for (row in cacheRows(c)) {
            if (row.component == a.componentName.flattenToString() && row.accountId == a.id &&
                (VvmMailboxPolicy.sourceScope(row.sourceData) != scope ||
                    VvmMailboxPolicy.MessageKey.parse(row.sourceData) !in snapshot.first) &&
                !MailboxMutationJournal.pending(c, row.sourceData)) {
                if (MailboxEnrollment.scope(c, a) != scope) throw IOException("Mailbox no longer approved")
                removeLocal(c, row)
            }
        }
        return metadata.size
    }

    @Synchronized
    fun mutate(c: Context, a: PhoneAccountHandle, localId: Long, key: VvmMailboxPolicy.MessageKey,
               action: MailboxMutationJournal.Action): Boolean = try {
        mutateInternal(c, a, localId, key, action).also {
            Diag.record(c, if (it) Event.MAILBOX_MUTATION_CONFIRMED else Event.MAILBOX_MUTATION_FAILED)
        }
    } catch (e: Throwable) { Diag.record(c, Event.MAILBOX_MUTATION_FAILED); throw e }

    private fun mutateInternal(c: Context, a: PhoneAccountHandle, localId: Long, key: VvmMailboxPolicy.MessageKey,
               action: MailboxMutationJournal.Action): Boolean {
        val scope = MailboxEnrollment.scope(c, a) ?: return false
        if (row(c, a, key)?.id != localId) return false
        if (!MailboxMutationJournal.stage(c, scope, key, action)) return false
        Diag.record(c, Event.MAILBOX_MUTATION_PENDING)
        val confirmed = MailboxNetwork.withClient(c, a, writeMode = true) { client ->
            when (action) {
                MailboxMutationJournal.Action.READ -> client.markSeen(key)
                MailboxMutationJournal.Action.DELETE -> client.removeSelected(key)
            }
        }
        if (!confirmed || MailboxEnrollment.scope(c, a) != scope || row(c, a, key)?.id != localId) return false
        val uri = ContentUris.withAppendedId(sourceUri(c), localId)
        val result = when (action) {
            MailboxMutationJournal.Action.READ -> {
                val values = ContentValues().apply {
                    put(VoicemailContract.Voicemails.IS_READ, 1); put(VoicemailContract.Voicemails.DIRTY, 0)
                }
                c.contentResolver.update(uri, values, selection(), args(c, a, key)) == 1
            }
            MailboxMutationJournal.Action.DELETE ->
                c.contentResolver.delete(uri, selection(), args(c, a, key)) == 1
        }
        return result && MailboxMutationJournal.complete(c, scope, key, action)
    }

    @Synchronized
    fun download(c: Context, a: PhoneAccountHandle, localId: Long, key: VvmMailboxPolicy.MessageKey): Boolean {
        Diag.record(c, Event.MAILBOX_AUDIO_ATTEMPTED)
        return try {
            downloadInternal(c, a, localId, key).also {
                Diag.record(c, if (it) Event.MAILBOX_AUDIO_OK else Event.MAILBOX_AUDIO_FAILED)
            }
        } catch (e: Throwable) { Diag.record(c, Event.MAILBOX_AUDIO_FAILED); throw e }
    }

    private fun downloadInternal(c: Context, a: PhoneAccountHandle, localId: Long, key: VvmMailboxPolicy.MessageKey): Boolean {
        if (row(c, a, key)?.id != localId) return false
        val downloaded = cacheRows(c).filter { it.hasAudio }
        if (downloaded.size >= 20 && downloaded.none { it.id == localId }) return false
        val audio = MailboxNetwork.withClient(c, a) { client -> MailboxMime.audio(client.fetch(key).raw) }
            ?: return false
        if (MailboxEnrollment.approved(c, a) == null || row(c, a, key)?.id != localId) return false
        val uri = ContentUris.withAppendedId(sourceUri(c), localId)
        val v = ContentValues().apply {
            put(VoicemailContract.Voicemails.MIME_TYPE, audio.type)
            put(VoicemailContract.Voicemails.HAS_CONTENT, 0)
        }
        if (c.contentResolver.update(uri, v, selection(), args(c, a, key)) != 1) return false
        c.contentResolver.openOutputStream(uri, "wt")?.use { it.write(audio.bytes) } ?: return false
        if (MailboxEnrollment.approved(c, a) == null || row(c, a, key)?.id != localId) return false
        val ready = ContentValues().apply { put(VoicemailContract.Voicemails.HAS_CONTENT, 1) }
        return c.contentResolver.update(uri, ready, selection(), args(c, a, key)) == 1
    }
}
