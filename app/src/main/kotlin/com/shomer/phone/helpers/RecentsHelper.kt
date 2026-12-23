package com.shomer.phone.helpers

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.provider.CallLog.Calls
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import org.fossify.commons.extensions.*
import org.fossify.commons.helpers.*
import org.fossify.commons.models.contacts.Contact
import com.shomer.phone.R
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.extensions.getAvailableSIMCardLabels
import com.shomer.phone.models.HistoryIdentity
import com.shomer.phone.models.RecentCall
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ConcurrentHashMap

class RecentsHelper(private val context: Context) {
    companion object {
        const val QUERY_LIMIT = 100
        const val MAX_IMPORT_CALLS = 10_000
        const val MAX_HISTORY_READ = 20_000
        private const val PROVIDER_PAGE = 200
        private val extendedProviderIds = ConcurrentHashMap<Long, Int>()
        private val nextExtendedDisplayId = AtomicInteger(-1_000_000_000)

        private fun displayId(providerId: Long): Int =
            if (providerId in 1..Int.MAX_VALUE.toLong()) providerId.toInt()
            else extendedProviderIds.computeIfAbsent(providerId) { nextExtendedDisplayId.getAndDecrement() }
    }

    data class MutationResult(val deleted: Int = 0, val failed: Int = 0, val permissionDenied: Boolean = false)
    data class RestoreResult(
        val inserted: Int = 0, val duplicates: Int = 0, val skipped: Int = 0,
        val failed: Int = 0, val permissionDenied: Boolean = false
    )

    private val resolver get() = context.contentResolver
    private val homeCountry by lazy { runCatching {
        val phone = context.getSystemService(TelephonyManager::class.java)
        listOf(phone?.simCountryIso, phone?.networkCountryIso)
            .firstOrNull { !it.isNullOrBlank() }.orEmpty().uppercase(Locale.ROOT)
    }.getOrDefault("") }
    private val region by lazy { homeCountry.ifBlank { Locale.getDefault().country.uppercase(Locale.ROOT) } }

    fun exactNumber(number: String) =
        CallHistoryPolicy.exactNumber(number) { PhoneNumberUtils.formatNumberToE164(it, region) }

    /** For matching a call to a contact, and for hiding the calls of hidden contacts. */
    private fun nameKey(number: String) = CallHistoryPolicy.nameKey(number, homeCountry, ::exactNumber)

    /** The contacts as last read by [getRecentCalls]. */
    @Volatile private var latestCallers: CallerNames? = null

    internal fun callerNames(contacts: List<Contact>) = CallerNames(contacts, ::nameKey)

    private fun contactsKey(contact: Contact): Set<String> =
        contact.phoneNumbers.mapNotNull { nameKey(it.value) }.toSet()

    private data class Visibility(val privateContacts: List<Contact>, val hidden: Set<String>, val blocked: ArrayList<org.fossify.commons.models.BlockedNumber>)

    private fun privacy(): Visibility {
        val hidePrivate = SMT_PRIVATE in context.baseConfig.ignoredContactSources
        val cursor = context.getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true)
        val private = try { MyContactsContentProvider.getContacts(context, cursor) } finally { runCatching { cursor?.close() } }
        val blocked = runCatching { context.getBlockedNumbers() }.getOrElse { ArrayList() }
        return if (hidePrivate) Visibility(emptyList(), private.flatMap(::contactsKey).toSet(), blocked)
        else Visibility(private, emptySet(), blocked)
    }

    private fun allowed(call: RecentCall, visibility: Visibility): Boolean =
        call.isUnknownNumber || (nameKey(call.phoneNumber) !in visibility.hidden &&
            !context.isNumberBlocked(call.phoneNumber, visibility.blocked))

    private val projection = arrayOf(Calls._ID, Calls.NUMBER, Calls.CACHED_NAME, Calls.CACHED_PHOTO_URI,
        Calls.DATE, Calls.DURATION, Calls.TYPE, Calls.PHONE_ACCOUNT_ID, Calls.PHONE_ACCOUNT_COMPONENT_NAME,
        Calls.NUMBER_PRESENTATION)

    /** Queries fresh pages by provider ID + timestamp; never merges an old displayed snapshot back into the provider view. */
    @SuppressLint("MissingPermission")
    private fun providerRows(limit: Int, predicate: (RecentCall) -> Boolean = { true }): List<RecentCall> {
        check(context.hasPermission(PERMISSION_READ_CALL_LOG))
        val results = ArrayList<RecentCall>()
        val contactsAllowed = context.hasPermission(PERMISSION_READ_CONTACTS)
        val accounts = context.getAvailableSIMCardLabels().associateBy { it.handle.componentName.flattenToString() to it.handle.id }
        var prior: HistoryIdentity.Live? = null
        var visited = 0
        while (results.size < limit && visited < MAX_HISTORY_READ + 1) {
            val page = minOf(PROVIDER_PAGE, limit - results.size, MAX_HISTORY_READ + 1 - visited)
            val uri = if (isNougatPlus()) Calls.CONTENT_URI.buildUpon().appendQueryParameter(Calls.LIMIT_PARAM_KEY, page.toString()).build()
                else Calls.CONTENT_URI
            val after = prior
            val selection = after?.let { "(${Calls.DATE} < ? OR (${Calls.DATE} = ? AND ${Calls._ID} < ?))" }
            val args = after?.let { arrayOf(it.timestamp.toString(), it.timestamp.toString(), it.rowId.toString()) }
            val sort = "${Calls.DATE} DESC, ${Calls._ID} DESC" + if (isNougatPlus()) "" else " LIMIT $page"
            var read = 0
            checkNotNull(resolver.query(uri, projection, selection, args, sort)) { "Call History is unavailable" }.use { cursor ->
                while (read < page && cursor.moveToNext()) {
                    val presentation = if (cursor.isNull(9)) 0 else cursor.getInt(9)
                    val origin = HistoryIdentity.Live(cursor.getLong(0), cursor.getLong(4), cursor.getString(1),
                        cursor.getString(8), cursor.getString(7), presentation, cursor.getInt(6), cursor.isNull(9))
                    check(prior == null || origin.timestamp < prior!!.timestamp ||
                        (origin.timestamp == prior!!.timestamp && origin.rowId < prior!!.rowId)) {
                        "Call History changed while reading"
                    }
                    prior = origin
                    read++
                    visited++
                    val number = CallHistoryPolicy.visibleNumber(origin.providerNumber, presentation)
                    val sim = accounts[origin.accountComponent to origin.accountId]
                    val entry = RecentCall(
                        id = displayId(origin.rowId),
                        phoneNumber = number.orEmpty(),
                        name = if (number == null) context.getString(R.string.unknown) else if (!contactsAllowed) number
                               else cursor.getString(2)?.takeUnless { it.isBlank() || it == "-1" } ?: number,
                        photoUri = if (number == null || !contactsAllowed) "" else cursor.getString(3).orEmpty(),
                        startTS = origin.timestamp, duration = cursor.getInt(5), type = origin.type,
                        simID = sim?.slotIndex?.plus(1) ?: -1, simColor = sim?.color ?: -1,
                        specificNumber = "", specificType = "", isUnknownNumber = number == null, historyIdentity = origin
                    )
                    if (predicate(entry)) results.add(entry)
                }
            }
            if (read < page) break
        }
        return results
    }

    fun getRecentCalls(
        previousRecents: List<RecentCall> = emptyList(),
        queryLimit: Int = QUERY_LIMIT,
        onUnavailable: (() -> Unit)? = null,
        callback: (List<RecentCall>) -> Unit,
    ) {
        ensureBackgroundThread {
            if (!context.hasPermission(PERMISSION_READ_CALL_LOG)) {
                onUnavailable?.invoke()
                return@ensureBackgroundThread callback(emptyList())
            }
            val found = runCatching {
                synchronized(CallArchive.providerAndArchiveLock) {
                    val visibility = privacy()
                    val calls = providerRows(queryLimit.coerceIn(1, MAX_HISTORY_READ)) { allowed(it, visibility) }
                    runCatching { CallArchive.get(context).preserve(calls, ::exactNumber) }
                    calls to visibility.privateContacts
                }
            }.getOrElse {
                onUnavailable?.invoke()
                return@ensureBackgroundThread callback(emptyList())
            }
            val (calls, privateContacts) = found
            if (!context.hasPermission(PERMISSION_READ_CONTACTS)) {
                return@ensureBackgroundThread callback(calls)
            }
            try {
                // Not merged: a second card with the same name can hold the number that called.
                context.getVisibleContacts(onlyWithNumbers = true, mergeDuplicates = false) { contacts ->
                    ensureBackgroundThread {
                        callback(runCatching { enrich(calls, contacts + privateContacts) }.getOrDefault(calls))
                    }
                }
            } catch (_: Exception) {
                callback(calls)
            }
        }
    }

    /** The private notification preview reads only; it does not update the local archive or mark calls as read. */
    fun readMissedPreview(callback: (Result<List<RecentCall>>) -> Unit) {
        ensureBackgroundThread {
            callback(runCatching {
                check(context.hasPermission(PERMISSION_READ_CALL_LOG))
                synchronized(CallArchive.providerAndArchiveLock) {
                    val visibility = privacy()
                    providerRows(QUERY_LIMIT) { isMissedHistoryType(it.type) && allowed(it, visibility) }
                }
            })
        }
    }

    /** Names every call from the contacts as they are now, so calls from before an import get their names too. */
    private fun enrich(calls: List<RecentCall>, contacts: List<Contact>): List<RecentCall> {
        val callers = callerNames(contacts)
        latestCallers = callers
        return named(calls, callers)
    }

    private fun named(calls: List<RecentCall>, callers: CallerNames): List<RecentCall> =
        calls.map { call ->
            if (call.isUnknownNumber) return@map call
            val name = callers.name(call.phoneNumber) ?: return@map call
            val match = callers.contact(call.phoneNumber) ?: return@map call.copy(name = name, photoUri = "")
            val entry = callers.entry(match, call.phoneNumber)
            call.copy(
                name = name,
                photoUri = match.photoUri,
                specificNumber = entry?.value.orEmpty(),
                specificType = entry?.let { context.getPhoneNumberTypeText(it.type, it.label) }.orEmpty()
            )
        }

    fun getGroupedRecentCalls(
        previousRecents: List<RecentCall> = emptyList(),
        queryLimit: Int = QUERY_LIMIT,
        onUnavailable: (() -> Unit)? = null,
        callback: (List<RecentCall>) -> Unit,
    ) = getRecentCalls(previousRecents, queryLimit, onUnavailable) { callback(groupSubsequentCalls(it)) }

    fun groupSubsequentCalls(calls: List<RecentCall>): List<RecentCall> {
        val groups = ArrayList<MutableList<RecentCall>>()
        for (call in calls) {
            val last = groups.lastOrNull()?.firstOrNull()
            val a = last?.historyIdentity as? HistoryIdentity.Live
            val b = call.historyIdentity as? HistoryIdentity.Live
            val number = exactNumber(call.phoneNumber)
            if (last != null && a != null && b != null && !last.isUnknownNumber && !call.isUnknownNumber &&
                last.dayCode == call.dayCode && a.accountComponent == b.accountComponent &&
                a.accountId == b.accountId && !a.accountId.isNullOrBlank() &&
                number != null && exactNumber(last.phoneNumber) == number
            ) {
                groups.last().add(call)
            } else {
                groups.add(arrayListOf(call))
            }
        }
        return groups.map { if (it.size == 1) it.first() else it.first().copy(groupedCalls = it) }
    }

    /** All UI/archive routes share the same permission and privacy filtering. */
    fun mergedHistory(logCalls: List<RecentCall>, number: String? = null, limit: Int = 1_000,
        offset: Int = 0): List<RecentCall> {
        if (!context.hasPermission(PERMISSION_READ_CALL_LOG)) return emptyList()
        val selectedKey = number?.let(::exactNumber)
        if (number != null && selectedKey == null) return emptyList()
        val visibility = privacy()
        val live = logCalls.filter { allowed(it, visibility) && (selectedKey == null || selectedKey == exactNumber(it.phoneNumber)) }
        fun liveKey(call: RecentCall): List<Any?>? = when (val origin = call.historyIdentity) {
            is HistoryIdentity.Live -> listOf(origin.rowId, call.startTS, call.phoneNumber, call.type, origin.accountComponent, origin.accountId, origin.presentation)
            is HistoryIdentity.Archived -> listOf(origin.originalSystemId, call.startTS, call.phoneNumber, call.type, origin.accountComponent, origin.accountId, origin.presentation)
            else -> null
        }

        val current = live.mapNotNull(::liveKey).toHashSet()
        val archive = ArrayList<RecentCall>()
        var index = 0
        val needed = (offset + limit).coerceAtMost(MAX_HISTORY_READ)
        while (archive.size < needed && index < MAX_HISTORY_READ) {
            val page = CallArchive.get(context).getCalls(selectedKey, PROVIDER_PAGE, index)
            archive += page.filter { allowed(it, visibility) && liveKey(it) !in current }
            index += page.size
            if (page.size < PROVIDER_PAGE) break
        }
        // Archived calls keep the name they had when saved: name them like the calls still on the phone.
        val archived = latestCallers?.takeIf { context.hasPermission(PERMISSION_READ_CONTACTS) }?.let { named(archive, it) } ?: archive
        return (live + archived).sortedByDescending { it.startTS }.drop(offset).take(limit)
    }

    fun getHistoryForExport(callback: (Result<List<RecentCall>>) -> Unit) {
        ensureBackgroundThread {
            val exported = runCatching {
                check(context.hasPermission(PERMISSION_READ_CALL_LOG)) { "Call History permission is required" }
                val snapshot = synchronized(CallArchive.providerAndArchiveLock) {
                    val live = providerRows(MAX_HISTORY_READ + 1)
                    if (live.size > MAX_HISTORY_READ) throw PortFiles.FileTooLarge()
                    mergedHistory(live, limit = MAX_IMPORT_CALLS + 1).also {
                        if (it.size > MAX_IMPORT_CALLS) throw PortFiles.FileTooLarge()
                    }
                }
                check(context.hasPermission(PERMISSION_READ_CALL_LOG)) { "Call History permission was lost" }
                snapshot.map { it.copy(photoUri = "", groupedCalls = null, historyIdentity = null) }
            }
            callback(exported)
        }
    }

    private fun exactProviderSelector(row: HistoryIdentity.Live): Pair<String, Array<String>> {
        return CallHistoryPolicy.exactSelector(listOf(
            Calls._ID to row.rowId.toString(), Calls.DATE to row.timestamp.toString(),
            Calls.NUMBER to row.providerNumber, Calls.PHONE_ACCOUNT_COMPONENT_NAME to row.accountComponent,
            Calls.PHONE_ACCOUNT_ID to row.accountId, Calls.TYPE to row.type.toString(),
            Calls.NUMBER_PRESENTATION to row.presentation.takeUnless { row.presentationWasNull }?.toString()
        ))
    }

    fun removeRecentCalls(calls: List<RecentCall>, callback: (MutationResult) -> Unit) {
        ensureBackgroundThread {
            val rows = CallHistoryPolicy.filteredLeaves(calls) { true }.distinctBy { it.historyIdentity }
            if (!context.hasPermission(PERMISSION_WRITE_CALL_LOG) || !context.hasPermission(PERMISSION_READ_CALL_LOG)) {
                return@ensureBackgroundThread callback(MutationResult(failed = rows.size, permissionDenied = true))
            }
            var deleted = 0
            var failed = 0
            synchronized(CallArchive.providerAndArchiveLock) {
                for (call in rows) {
                    val ok = runCatching {
                        when (val origin = call.historyIdentity) {
                            is HistoryIdentity.Live -> {
                                val (selection, args) = exactProviderSelector(origin)
                                // One provider transaction validates the exact live identity. Stale is not success.
                                if (resolver.delete(Calls.CONTENT_URI, selection, args) != 1) false
                                else {
                                    CallArchive.get(context).deleteMirror(origin, call.phoneNumber)
                                    true
                                }
                            }
                            is HistoryIdentity.Archived -> CallArchive.get(context).deleteArchived(origin) == 1
                            null -> false
                        }
                    }.getOrDefault(false)
                    if (ok) deleted++ else failed++
                }
            }
            if (deleted > 0) RecentsCache.clear(context)
            callback(MutationResult(deleted, failed))
        }
    }

    @SuppressLint("MissingPermission")
    fun removeAllRecentCalls(activity: SimpleActivity, callback: (MutationResult) -> Unit) {
        activity.handlePermission(PERMISSION_WRITE_CALL_LOG) { granted ->
            if (!granted || !context.hasPermission(PERMISSION_READ_CALL_LOG)) {
                return@handlePermission callback(MutationResult(permissionDenied = true))
            }
            ensureBackgroundThread {
                val result = synchronized(CallArchive.providerAndArchiveLock) {
                    var deleted = 0
                    var failed = 0
                    try {
                        deleted = resolver.delete(Calls.CONTENT_URI, null, null)
                        // Do not clear the archive if the provider still has calls (partial/unknown).
                        val remaining = providerRows(1)
                        if (remaining.isEmpty()) deleted += CallArchive.get(context).clear()
                        else failed = 1
                    } catch (_: Exception) {
                        failed = 1
                    }
                    MutationResult(deleted, failed)
                }
                if (result.deleted > 0) RecentsCache.clear(context)
                callback(result)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun restoreRecentCalls(activity: SimpleActivity, objects: List<RecentCall>, callback: (RestoreResult) -> Unit) {
        if (objects.size > MAX_IMPORT_CALLS) return callback(RestoreResult(skipped = objects.size))
        activity.handlePermission(PERMISSION_WRITE_CALL_LOG) { granted ->
            if (!granted || !context.hasPermission(PERMISSION_READ_CALL_LOG)) {
                return@handlePermission callback(RestoreResult(permissionDenied = true))
            }
            ensureBackgroundThread {
                val result = synchronized(CallArchive.providerAndArchiveLock) {
                    restoreVerified(objects)
                }
                if (result.inserted > 0) RecentsCache.clear(context)
                callback(result)
            }
        }
    }

    private fun restoreVerified(objects: List<RecentCall>): RestoreResult {
        fun key(call: RecentCall) = listOf(call.startTS, call.type, call.duration,
            if (call.isUnknownNumber) null else exactNumber(call.phoneNumber))
        val existing = runCatching { providerRows(MAX_HISTORY_READ + 1) }.getOrElse {
            return RestoreResult(failed = objects.size)
        }
        if (existing.size > MAX_HISTORY_READ) return RestoreResult(failed = objects.size)
        val existingOccurrences = RestoreOccurrences(existing.map(::key))
        val supported = setOf(Calls.INCOMING_TYPE, Calls.OUTGOING_TYPE, Calls.MISSED_TYPE,
            Calls.REJECTED_TYPE, Calls.BLOCKED_TYPE, Calls.VOICEMAIL_TYPE)
        var inserted = 0
        var duplicates = 0
        var skipped = 0
        var failed = 0
        for (call in objects.sortedBy { it.startTS }) {
            val number = call.phoneNumber
            if (call.startTS <= 0 || call.startTS > System.currentTimeMillis() + 86_400_000L ||
                call.duration !in 0..604_800 || call.type !in supported || call.groupedCalls != null ||
                (!call.isUnknownNumber && (number.length > 128 || exactNumber(number) == null))) {
                skipped++
                continue
            }
            val identity = key(call)
            if (existingOccurrences.consume(identity)) {
                duplicates++
                continue
            }
            val values = ContentValues().apply {
                put(Calls.NUMBER, if (call.isUnknownNumber) "" else number)
                put(Calls.NUMBER_PRESENTATION, if (call.isUnknownNumber) Calls.PRESENTATION_UNKNOWN else Calls.PRESENTATION_ALLOWED)
                put(Calls.TYPE, call.type)
                put(Calls.DATE, call.startTS)
                put(Calls.DURATION, call.duration)
                put(Calls.CACHED_NAME, if (call.isUnknownNumber) "" else call.name.take(256))
                put(Calls.NEW, 0)
                put(Calls.IS_READ, 1)
            }
            // Never import an old hardware/account ID from a portable backup.
            val accepted = runCatching {
                val uri = resolver.insert(Calls.CONTENT_URI, values) ?: return@runCatching false
                resolver.query(uri, arrayOf(Calls.DATE, Calls.TYPE, Calls.DURATION, Calls.NUMBER, Calls.NUMBER_PRESENTATION),
                    null, null, null)?.use { row ->
                    row.moveToFirst() && row.getLong(0) == call.startTS && row.getInt(1) == call.type &&
                        row.getInt(2) == call.duration &&
                        (if (call.isUnknownNumber) CallHistoryPolicy.visibleNumber(row.getString(3), row.getInt(4)) == null
                        else exactNumber(row.getString(3).orEmpty()) == exactNumber(number) &&
                            row.getInt(4) == Calls.PRESENTATION_ALLOWED)
                } == true
            }.getOrDefault(false)
            if (accepted) {
                inserted++
            } else {
                // The write may have committed; check fresh live rows on any later retry.
                failed++
            }
        }
        return RestoreResult(inserted, duplicates, skipped, failed)
    }
}
