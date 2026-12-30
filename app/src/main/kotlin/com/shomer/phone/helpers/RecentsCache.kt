package com.shomer.phone.helpers

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.BlockedNumberContract
import android.provider.CallLog
import com.shomer.phone.extensions.isOwnDefaultDialer
import com.shomer.phone.models.CallLogItem
import com.shomer.phone.models.RecentCall
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.helpers.PERMISSION_READ_CALL_LOG
import org.fossify.commons.helpers.PERMISSION_READ_CONTACTS
import org.fossify.commons.helpers.SMT_PRIVATE
import org.fossify.commons.helpers.ensureBackgroundThread
import java.io.File

/** Process memory only. Call/blocked observers stay active while Phone is stopped.
 * Public presentation and live call membership have separate revisions: a new call
 * evicts the page, not known public names. No cached private labels/recipient actions. */
internal object RecentsCache {
    const val MAX_ROWS = 500
    private const val MAX_LABELS = 1_000
    private val main = Handler(Looper.getMainLooper())
    internal data class Stamp(val calls: Long, val contacts: Long, val blocked: Long)
    internal data class Page(val stamp: Stamp, val source: Long, val grouped: Boolean,
        val limit: Int, val more: Boolean, val isDefaultDialer: Boolean,
        val rows: List<RecentCall>, val presentation: List<CallLogItem>, val needsReproof: Boolean)
    internal data class PublicLabel(val name: String, val photo: String, val number: String, val type: String)
    private val lock = Any()
    private var revision = Stamp(0, 0, 0)
    private var page: Page? = null
    private var labelsSource = -1L
    private val labels = LinkedHashMap<String, PublicLabel>()
    @Volatile private var callsObserved = false
    @Volatile private var blockedObserved = false
    private val listeners = LinkedHashSet<() -> Unit>()
    private val notify = Runnable { listeners.toList().forEach { it() } }

    // A Binder-thread observer invalidates before a resumed Activity can use old
    // data. UI changes are separately coalesced on Main; no query runs here.
    private val callsObserver = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) { invalidateCalls() }
    }
    private val blockedObserver = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) {
            synchronized(lock) { revision = revision.copy(blocked = revision.blocked + 1); page = null }
            scheduleUi()
        }
    }

    fun install(context: Context): Boolean {
        val app = context.applicationContext
        if (!app.hasPermission(PERMISSION_READ_CALL_LOG)) {
            invalidateCalls()
            return false
        }
        if (!callsObserved) callsObserved = runCatching {
            app.contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, callsObserver)
        }.isSuccess
        // We don't assume an unobserved block-list is immutable. A cache is only
        // eligible when both membership/visibility observers were registered.
        if (!blockedObserved) blockedObserved = runCatching {
            app.contentResolver.registerContentObserver(BlockedNumberContract.BlockedNumbers.CONTENT_URI, true, blockedObserver)
        }.isSuccess
        return callsObserved && blockedObserved
    }

    fun addListener(listener: () -> Unit) { listeners.add(listener) }
    fun removeListener(listener: () -> Unit) { listeners.remove(listener) }
    fun stamp(): Stamp = synchronized(lock) { revision }
    fun same(stamp: Stamp): Boolean = synchronized(lock) { revision == stamp }
    private fun scheduleUi() { main.removeCallbacks(notify); main.post(notify) }
    fun invalidateCalls() {
        synchronized(lock) { revision = revision.copy(calls = revision.calls + 1); page = null }
        scheduleUi()
    }

    /** Called before a Contacts observer's UI callback, not on ordinary app stop. */
    fun invalidateContacts() {
        synchronized(lock) {
            revision = revision.copy(contacts = revision.contacts + 1)
            page = null
            labels.clear()
            labelsSource = -1L
        }
    }

    // The cache can contain only authorized public display fields, not a caller
    // action grant. New recipient/action authority still comes from fresh index.
    fun current(context: Context, grouped: Boolean, limit: Int): Page? {
        if (!callsObserved || !blockedObserved || !context.hasPermission(PERMISSION_READ_CALL_LOG) ||
            !context.hasPermission(PERMISSION_READ_CONTACTS) || SMT_PRIVATE in context.baseConfig.ignoredContactSources ||
            !PhoneContactsIndex.historyRetentionAllowed(context)) return null
        val source = PhoneContactsIndex.sourceRevision()
        val candidate = synchronized(lock) {
            page?.takeIf { it.stamp == revision && it.source == source && it.grouped == grouped &&
                (it.limit >= limit || !it.more) }
        } ?: return null
        // Role changes affect BlockedNumbers visibility, even if neither provider
        // emitted a notification. Never reuse a page under a different role.
        if (runCatching { context.isOwnDefaultDialer() }.getOrNull() != candidate.isDefaultDialer) return null
        return candidate.takeIf { same(it.stamp) && PhoneContactsIndex.sourceRevision() == source }
    }

    fun store(context: Context, candidate: Page, verifiedLabels: Map<String, PublicLabel>) {
        if (!callsObserved || !blockedObserved || candidate.rows.size > MAX_ROWS ||
            !context.hasPermission(PERMISSION_READ_CALL_LOG) || !context.hasPermission(PERMISSION_READ_CONTACTS) ||
            !PhoneContactsIndex.historyRetentionAllowed(context) ||
            candidate.source != PhoneContactsIndex.sourceRevision()) return
        synchronized(lock) {
            if (candidate.stamp != revision) return
            if (labelsSource != candidate.source) { labels.clear(); labelsSource = candidate.source }
            for ((number, label) in verifiedLabels) {
                if (labels.size >= MAX_LABELS && number !in labels) labels.remove(labels.keys.first())
                labels[number] = label
            }
            if (SMT_PRIVATE !in context.baseConfig.ignoredContactSources) {
                page = candidate
                PhonePerf.record("recents_cache_store")
            }
        }
    }

    /** A failed proof under this exact revision must not leave an older display
     * cache behind. Do not advance the revision of the raw result being delivered. */
    fun discardIfCurrent(stamp: Stamp) {
        synchronized(lock) {
            if (stamp != revision) return
            page = null
            labels.clear()
            labelsSource = -1L
        }
    }

    /** Fresh provider membership and blocked/private visibility were already
     * checked by the worker. Reuse only observed, same-source public names for
     * numbers encountered again; never merge old call rows into a new page. */
    fun labelRows(context: Context, started: Stamp, source: Long, rows: List<RecentCall>): List<RecentCall> {
        if (!context.hasPermission(PERMISSION_READ_CONTACTS) || !PhoneContactsIndex.historyRetentionAllowed(context)) return rows
        val keys = synchronized(lock) {
            if (started.contacts != revision.contacts || labelsSource != source || labels.isEmpty()) return rows
            rows.map { if (it.isUnknownNumber) null else labels[it.phoneNumber] }
        }
        return rows.mapIndexed { index, row ->
            val label = keys[index]
            if (label == null) row else row.copy(name = label.name, photoUri = label.photo,
                specificNumber = label.number, specificType = label.type)
        }
    }

    fun preload(context: Context) {
        val app = context.applicationContext
        ensureBackgroundThread { clearLegacyDisk(app) }
    }

    fun clear(context: Context) {
        // Explicit mutations invalidate even if an OEM omits its observer signal.
        invalidateCalls()
        clearLegacyDisk(context)
    }

    private fun clearLegacyDisk(context: Context) {
        runCatching { File(context.cacheDir, "dumberkit_recent_calls.json").delete() }
    }
}
