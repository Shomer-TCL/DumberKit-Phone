package com.shomer.phone.vvm

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.VoicemailContract
import android.telecom.PhoneAccountHandle
import java.io.IOException
import java.io.Closeable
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
    private fun args(c: Context, a: PhoneAccountHandle, key: VvmMailboxPolicy.MessageKey, scope: String? = null) =
        arrayOf(c.packageName, a.componentName.flattenToString(), a.id,
            key.sourceData(scope ?: MailboxEnrollment.scope(c, a) ?: throw IOException("Mailbox not approved")))
    private fun sourceUri(c: Context) = VoicemailContract.Voicemails.buildSourceUri(c.packageName)
    private data class Row(val id: Long, val dirty: Boolean, val seen: Boolean)
    private fun row(c: Context, a: PhoneAccountHandle, key: VvmMailboxPolicy.MessageKey, scope: String? = null): Row? {
        val cursor = c.contentResolver.query(sourceUri(c), columns, selection(), args(c, a, key, scope), null)
            ?: throw IOException("Voicemail provider unavailable")
        cursor.use {
            if (!it.moveToFirst()) return null
            val row = Row(it.getLong(0), it.getInt(1) != 0, it.getInt(2) != 0)
            if (it.moveToNext()) throw IOException("Ambiguous voicemail row")
            return row
        }
    }

    private data class CacheRow(val id: Long, val component: String?, val accountId: String?, val sourceData: String, val hasAudio: Boolean, val date: Long)
    private fun cacheRows(c: Context): List<CacheRow> {
        val result = ArrayList<CacheRow>()
        val projection = arrayOf(VoicemailContract.Voicemails._ID,
            VoicemailContract.Voicemails.PHONE_ACCOUNT_COMPONENT_NAME, VoicemailContract.Voicemails.PHONE_ACCOUNT_ID,
            VoicemailContract.Voicemails.SOURCE_DATA, VoicemailContract.Voicemails.HAS_CONTENT, VoicemailContract.Voicemails.DATE)
        val cursor = c.contentResolver.query(sourceUri(c), projection,
            "${VoicemailContract.Voicemails.SOURCE_PACKAGE} = ? AND ${VoicemailContract.Voicemails.DELETED} = 0",
            arrayOf(c.packageName), null) ?: throw IOException("Voicemail cache unavailable")
        cursor.use {
            while (it.moveToNext()) {
                val source = it.getString(3) ?: continue
                if (VvmMailboxPolicy.MessageKey.parse(source) == null) continue
                if (result.size >= 4096) throw IOException("Voicemail cache requires manual review")
                result.add(CacheRow(it.getLong(0), it.getString(1), it.getString(2), source, it.getInt(4) == 1, it.getLong(5)))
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
        audioPrefs(c).edit().remove(row.sourceData).apply()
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
    data class Snapshot(val size: Int, val unread: Int, val pendingReads: Boolean)

    fun refresh(c: Context, a: PhoneAccountHandle): Int = refreshSnapshot(c, a).size

    @Synchronized
    fun refreshSnapshot(c: Context, a: PhoneAccountHandle, cancel: MailboxCancel? = null): Snapshot {
        Diag.record(c, Event.MAILBOX_SYNC_ATTEMPTED)
        return try {
            refreshInternal(c, a, cancel).also {
                Diag.record(c, Event.MAILBOX_SYNC_OK)
                if (it.size == 0) Diag.record(c, Event.MAILBOX_SYNC_EMPTY)
            }
        } catch (e: Throwable) { Diag.record(c, Event.MAILBOX_SYNC_FAILED); throw e }
    }

    private fun refreshInternal(c: Context, a: PhoneAccountHandle, cancel: MailboxCancel?): Snapshot {
        val session = MailboxEnrollment.approvedSession(c, a) ?: throw IOException("Mailbox not approved")
        val scope = session.scope
        val guard = MailboxEnrollment.approvalGuard(c, a, session)
        var recheckAt = 0L
        val pendingReads = MailboxMutationJournal.pendingReads(c, scope)
        val completedReads = HashSet<VvmMailboxPolicy.MessageKey>()
        fun ensureCurrent() {
            if (cancel?.active() == false || !guard()) throw IOException("Mailbox no longer approved")
            val now = System.nanoTime()
            if (now >= recheckAt) {
                if (MailboxEnrollment.approvedSession(c, a) != session) throw IOException("Mailbox no longer approved")
                recheckAt = now + 250_000_000L
            }
        }
        val snapshot = MailboxNetwork.withClient(c, a, writeMode = pendingReads.isNotEmpty(), cancel = cancel) { client ->
            val keys = client.keys()
            // Only already requested, idempotent READ operations may replay; never DELETE or UNREAD.
            for (key in pendingReads) {
                ensureCurrent()
                if (key !in keys) completedReads.add(key) // old UID/generation absent, retire stale read only
                else if (row(c, a, key, scope) != null && client.markSeen(key)) completedReads.add(key)
            }
            val metadata = keys.mapNotNull(client::metadata)
            if (!MailboxSyncPolicy.isComplete(keys, metadata)) throw IOException("Incomplete mailbox snapshot")
            keys.toSet() to metadata
        }
        val metadata = snapshot.second
        ensureCurrent()
        // No provider cache mutation until all exact metadata validated.
        for (key in completedReads) MailboxMutationJournal.complete(c, scope, key, MailboxMutationJournal.Action.READ)
        // A confirmed flag in a complete snapshot also resolves the exact explicit UNREAD.
        for (m in metadata) if (!m.seen)
            MailboxMutationJournal.complete(c, scope, m.key, MailboxMutationJournal.Action.UNREAD)
        // Exact identity absent from the authenticated full UID list: retire obsolete local
        // journal entries only. This does not issue a DELETE or retarget a changed UIDVALIDITY.
        MailboxMutationJournal.retireAbsent(c, scope, snapshot.first)
        for (m in metadata) {
            ensureCurrent()
            val old = row(c, a, m.key, scope)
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
                if (c.contentResolver.update(uri, v, selection(), args(c, a, m.key, scope)) != 1)
                    throw IOException("Provider update failed")
            }
        }
        ensureCurrent()
        // Authoritative complete UID SEARCH: remove obsolete local cache rows only, never IMAP DELETE.
        for (row in cacheRows(c)) {
            if (row.component == a.componentName.flattenToString() && row.accountId == a.id &&
                (VvmMailboxPolicy.sourceScope(row.sourceData) != scope ||
                    VvmMailboxPolicy.MessageKey.parse(row.sourceData) !in snapshot.first) &&
                !MailboxMutationJournal.pending(c, row.sourceData)) {
                ensureCurrent()
                removeLocal(c, row)
            }
        }
        ensureCurrent()
        return Snapshot(metadata.size, metadata.count { !it.seen }, MailboxMutationJournal.pendingReads(c, scope).isNotEmpty())
    }

    @Synchronized
    fun mutate(c: Context, a: PhoneAccountHandle, localId: Long, key: VvmMailboxPolicy.MessageKey,
               action: MailboxMutationJournal.Action): Boolean {
        var confirmed = false
        var permanent = false
        try {
            confirmed = mutateInternal(c, a, localId, key, action)
            Diag.record(c, if (confirmed) Event.MAILBOX_MUTATION_CONFIRMED else Event.MAILBOX_MUTATION_FAILED)
            return confirmed
        } catch (e: Throwable) {
            permanent = (e as? MailboxNetwork.Failure)?.permanent == true
            Diag.record(c, Event.MAILBOX_MUTATION_FAILED)
            throw e
        } finally {
            // Revalidate unread state only from a complete current snapshot. Failed READ
            // may replay as exact idempotent journal intent; DELETE never auto-replays.
            runCatching { MailboxSync.mutationChanged(c, a, confirmed, permanent) }
        }
    }

    private fun mutateInternal(c: Context, a: PhoneAccountHandle, localId: Long, key: VvmMailboxPolicy.MessageKey,
               action: MailboxMutationJournal.Action): Boolean {
        val scope = MailboxEnrollment.scope(c, a) ?: return false
        if (row(c, a, key)?.id != localId) return false
        if (!MailboxMutationJournal.stage(c, scope, key, action)) return false
        Diag.record(c, Event.MAILBOX_MUTATION_PENDING)
        val confirmed = MailboxNetwork.withClient(c, a, writeMode = true) { client ->
            when (action) {
                MailboxMutationJournal.Action.READ -> client.markSeen(key)
                MailboxMutationJournal.Action.UNREAD -> client.markUnseen(key)
                MailboxMutationJournal.Action.DELETE -> client.removeSelected(key)
            }
        }
        if (!confirmed || MailboxEnrollment.scope(c, a) != scope || row(c, a, key)?.id != localId) return false
        val uri = ContentUris.withAppendedId(sourceUri(c), localId)
        val result = when (action) {
            MailboxMutationJournal.Action.READ, MailboxMutationJournal.Action.UNREAD -> {
                val values = ContentValues().apply {
                    put(VoicemailContract.Voicemails.IS_READ, if (action == MailboxMutationJournal.Action.READ) 1 else 0); put(VoicemailContract.Voicemails.DIRTY, 0)
                }
                c.contentResolver.update(uri, values, selection(), args(c, a, key)) == 1
            }
            MailboxMutationJournal.Action.DELETE ->
                c.contentResolver.delete(uri, selection(), args(c, a, key)) == 1
        }
        return result && MailboxMutationJournal.complete(c, scope, key, action)
    }

    private const val MAX_AUDIO_ROWS = 20
    private val audioLock = Any()
    private val pins = HashMap<Pair<Long, String>, Int>()
    private fun audioPrefs(c: Context) = c.getSharedPreferences("shomer_vvm_audio_access", Context.MODE_PRIVATE)

    fun pinAudio(c: Context, id: Long, source: String): Closeable {
        if (VvmMailboxPolicy.MessageKey.parse(source) == null) return Closeable {}
        val key = id to source
        synchronized(audioLock) {
            pins[key] = (pins[key] ?: 0) + 1
            audioPrefs(c).edit().putLong(source, System.currentTimeMillis()).apply()
        }
        val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        return Closeable {
            if (closed.compareAndSet(false, true)) synchronized(audioLock) {
                val n = pins[key] ?: 0
                if (n <= 1) pins.remove(key) else pins[key] = n - 1
            }
        }
    }

    /** Only discard an unpinned own-source cached audio file after replacement audio is ready.
     * Keep the metadata row; this is never a remote or local voicemail deletion. */
    private fun makeAudioRoom(c: Context, a: PhoneAccountHandle, selectedId: Long): Boolean = synchronized(audioLock) {
        val access = audioPrefs(c)
        // A migration may already exceed the cap; release only enough unpinned files.
        repeat(MAX_AUDIO_ROWS) {
            val rows = cacheRows(c).filter { it.hasAudio }
            if (rows.size < MAX_AUDIO_ROWS || rows.any { it.id == selectedId }) return true
            val victim = rows.filter { it.id != selectedId && (it.id to it.sourceData) !in pins &&
                it.component != null && it.accountId != null }
                .sortedWith(compareBy<CacheRow> { it.component != a.componentName.flattenToString() || it.accountId != a.id }
                    .thenBy { access.getLong(it.sourceData, it.date) }).firstOrNull() ?: return false
            val uri = ContentUris.withAppendedId(sourceUri(c), victim.id)
            val match = arrayOf(c.packageName, victim.component!!, victim.accountId!!, victim.sourceData)
            val values = ContentValues().apply { put(VoicemailContract.Voicemails.HAS_CONTENT, 0) }
            if (c.contentResolver.update(uri, values, selection(), match) != 1) return false
            val released = runCatching {
                c.contentResolver.openOutputStream(uri, "wt")?.use { it.flush() } != null
            }.getOrDefault(false)
            access.edit().remove(victim.sourceData).apply()
            if (!released) return false
        }
        false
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
        val audio = MailboxNetwork.withClient(c, a) { client -> MailboxMime.audio(client.fetch(key).raw) }
            ?: return false
        if (MailboxEnrollment.approved(c, a) == null || row(c, a, key)?.id != localId) return false
        if (!makeAudioRoom(c, a, localId)) return false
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
