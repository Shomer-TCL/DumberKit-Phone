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
import com.shomer.phone.extensions.readShomerPrivateContacts
import com.shomer.phone.extensions.PrivateContactsStatus
import com.shomer.phone.extensions.isOwnDefaultDialer
import android.provider.BlockedNumberContract.BlockedNumbers
import org.fossify.commons.models.BlockedNumber
import android.os.Trace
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
    @Volatile private var latestSnapshot: java.lang.ref.WeakReference<PhoneContactsIndex.Snapshot>? = null

    internal fun callerNames(contacts: List<Contact>) = CallerNames(contacts, ::nameKey)

    private fun contactsKey(contact: Contact): Set<String> =
        contact.phoneNumbers.mapNotNull { nameKey(it.value) }.toSet()

    private data class Visibility(val privateContacts: List<Contact>, val hidden: Set<String>,
        val privateStatus: PrivateContactsStatus, val blocked: ArrayList<org.fossify.commons.models.BlockedNumber>,
        val isDefaultDialer: Boolean)

    private fun privacy(): Visibility {
        val hidePrivate = SMT_PRIVATE in context.baseConfig.ignoredContactSources
        val privateRead = context.readShomerPrivateContacts()
        // When a user explicitly hides private contacts, an unreadable installed provider
        // must not cause us to accidentally expose its previously hidden caller identities.
        if (hidePrivate && context.hasPermission(PERMISSION_READ_CONTACTS)) check(privateRead.readable)
        val privateContacts = privateRead.contacts
        val blocked = ArrayList<BlockedNumber>()
        val isDefaultDialer = context.isOwnDefaultDialer()
        if (isNougatPlus() && isDefaultDialer) {
            checkNotNull(resolver.query(BlockedNumbers.CONTENT_URI,
                arrayOf(BlockedNumbers.COLUMN_ID, BlockedNumbers.COLUMN_ORIGINAL_NUMBER, BlockedNumbers.COLUMN_E164_NUMBER),
                null, null, null)).use { cursor ->
                while (cursor.moveToNext()) {
                    val number = cursor.getString(1).orEmpty()
                    val normalized = cursor.getString(2) ?: number
                    blocked.add(BlockedNumber(cursor.getLong(0), number, normalized, normalized.trimToComparableNumber()))
                }
            }
        }
        return if (hidePrivate) Visibility(emptyList(), privateContacts.flatMap(::contactsKey).toSet(), PrivateContactsStatus.READY, blocked, isDefaultDialer)
        else Visibility(privateContacts, emptySet(), privateRead.status, blocked, isDefaultDialer)
    }

    private fun currentCallers(snapshot: PhoneContactsIndex.Snapshot?, visibility: Visibility): PhoneContactsIndex.Snapshot? =
        snapshot?.takeIf { CallHistoryPolicy.canUseHistoryLabels(PhoneContactsIndex.isCurrent(context, it) && PhoneContactsIndex.regionMatchesCurrent(context),
            it.privateRows, it.privateStatus, visibility.privateContacts, visibility.privateStatus) }

    private fun allowed(call: RecentCall, visibility: Visibility): Boolean =
        call.isUnknownNumber || (nameKey(call.phoneNumber) !in visibility.hidden &&
            !context.isNumberBlocked(call.phoneNumber, visibility.blocked))

    private val projection = arrayOf(Calls._ID, Calls.NUMBER, Calls.CACHED_NAME, Calls.CACHED_PHOTO_URI,
        Calls.DATE, Calls.DURATION, Calls.TYPE, Calls.PHONE_ACCOUNT_ID, Calls.PHONE_ACCOUNT_COMPONENT_NAME,
        Calls.NUMBER_PRESENTATION)

    /** Queries fresh pages by provider ID + timestamp; never merges an old displayed snapshot back into the provider view. */
    @SuppressLint("MissingPermission")
    private fun providerRows(limit: Int, before: HistoryIdentity.Live? = null, selectedKey: String? = null, predicate: (RecentCall) -> Boolean = { true }): List<RecentCall> {
        check(context.hasPermission(PERMISSION_READ_CALL_LOG))
        val results = ArrayList<RecentCall>()
        val contactsAllowed = context.hasPermission(PERMISSION_READ_CONTACTS)
        val accounts = context.getAvailableSIMCardLabels().associateBy { it.handle.componentName.flattenToString() to it.handle.id }
        var prior: HistoryIdentity.Live? = before
        var visited = 0
        val matcher = selectedKey?.let { ExactHistoryNumberMatcher(it, ::exactNumber) }
        // A selected history must inspect exact identity aliases, but only
        // matching calls get full objects, formatting or archive writes.
        val providerPage = if (selectedKey == null) PROVIDER_PAGE else 2_000
        while (results.size < limit && visited < MAX_HISTORY_READ + 1) {
            val page = minOf(providerPage, limit - results.size, MAX_HISTORY_READ + 1 - visited)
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
                    val id = cursor.getLong(0)
                    val date = cursor.getLong(4)
                    check(prior == null || date < prior!!.timestamp ||
                        (date == prior!!.timestamp && id < prior!!.rowId)) { "Call History changed while reading" }
                    // Identity of the scan boundary is just date/id. Read account
                    // and presentation details only for selected visible matches.
                    val raw = cursor.getString(1)
                    val number = CallHistoryPolicy.visibleNumber(raw, presentation)
                    read++
                    visited++
                    if (matcher != null && !matcher.matches(number)) {
                        prior = HistoryIdentity.Live(id, date, null, null, null, 0, 0)
                        continue
                    }
                    val origin = HistoryIdentity.Live(id, date, raw, cursor.getString(8), cursor.getString(7),
                        presentation, cursor.getInt(6), cursor.isNull(9))
                    prior = origin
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
            if (read == 0 || (matcher == null && read < page)) break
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
            latestSnapshot = null
            if (!context.hasPermission(PERMISSION_READ_CALL_LOG)) {
                onUnavailable?.invoke()
                return@ensureBackgroundThread callback(emptyList())
            }
            val found = runCatching {
                synchronized(CallArchive.providerAndArchiveLock) {
                    val visibility = privacy()
                    val calls = providerRows(queryLimit.coerceIn(1, MAX_HISTORY_READ)) { allowed(it, visibility) }
                    runCatching { CallArchive.get(context).preserve(calls, ::exactNumber) }
                    calls.map(::unlabelled)
                }
            }.getOrElse {
                onUnavailable?.invoke()
                return@ensureBackgroundThread callback(emptyList())
            }
            if (!context.hasPermission(PERMISSION_READ_CONTACTS))
                return@ensureBackgroundThread callback(found)
            PhoneContactsIndex.load(context) { snapshot ->
                ensureBackgroundThread {
                    val safe = runCatching {
                        check(context.hasPermission(PERMISSION_READ_CALL_LOG))
                        val visibility = privacy()
                        val rows = found.filter { allowed(it, visibility) }
                        val current = currentCallers(snapshot, visibility)
                        latestSnapshot = current?.let { java.lang.ref.WeakReference(it) }
                        current?.let { named(rows, it.callers) } ?: rows
                    }.getOrElse {
                        latestSnapshot = null
                        onUnavailable?.invoke()
                        emptyList()
                    }
                    callback(safe)
                }
            }
        }
    }

    /** Screen ownership can disappear while the provider/archive worker is busy.
     * Already admitted history preservation finishes, but abandoned screens do not
     * start another shared contacts read or label projection. */
    internal class PageRequest {
        @Volatile private var current = true
        fun active() = current
        fun cancel() { current = false }
    }

    internal data class Retainable(val rows: List<RecentCall>, val labels: Map<String, RecentsCache.PublicLabel>,
        val needsReproof: Boolean, val isDefaultDialer: Boolean)
    internal data class RecentPage(val rows: List<RecentCall>, val newCount: Int, val projectionGeneration: Long,
        val retainable: Retainable? = null)

    /** Retain only observed public display labels. Private companion/local names,
     * numbers/types derived from their contact entries and photos are never cached.
     * The raw call number is already authorized by the current CallLog visibility. */
    private fun retainable(rows: List<RecentCall>, snapshot: PhoneContactsIndex.Snapshot, visibility: Visibility): Retainable? {
        if (rows.size > RecentsCache.MAX_ROWS ||
            visibility.privateStatus !in setOf(PrivateContactsStatus.ABSENT, PrivateContactsStatus.READY)) return null
        val labels = LinkedHashMap<String, RecentsCache.PublicLabel>()
        var needsReproof = snapshot.privateRows.isNotEmpty() || snapshot.hasPhoneLocalPrivate
        val public = rows.map { row ->
            if (row.isUnknownNumber) return@map row
            val owners = snapshot.callers.labelOwners(row.phoneNumber)
            if (owners.any { it.isPrivate() }) {
                needsReproof = true
                return@map unlabelled(row)
            }
            if (owners.isNotEmpty() && row.name.isNotBlank()) {
                labels[row.phoneNumber] = RecentsCache.PublicLabel(row.name, row.photoUri,
                    row.specificNumber, row.specificType)
            }
            row
        }
        return Retainable(public, labels, needsReproof, visibility.isDefaultDialer)
    }

    /**
     * Screen-only fast path. Fresh, visibility-checked rows are drawn before preservation.
     * A warm, still-current caller index may name that first frame only after a fresh
     * matching privacy proof. Otherwise draw numbers only. Every continuation revalidates
     * the prefix and new rows, strips old labels and re-enriches both.
     * Preservation remains under the exact provider/archive lock used by delete/clear/import.
     */
    internal fun loadRecentPage(limit: Int, before: HistoryIdentity.Live? = null,
        prefix: List<RecentCall> = emptyList(), requestGeneration: Long,
        warm: PhoneContactsIndex.RetainedHistory? = null,
        cacheStamp: RecentsCache.Stamp, sourceRevision: Long,
        reuse: RecentsCache.Page? = null,
        freshSnapshot: PhoneContactsIndex.Snapshot? = null,
        request: PageRequest,
        early: ((RecentPage) -> Unit)? = null,
        complete: (Result<RecentPage>) -> Unit) {
        ensureBackgroundThread {
            if (!request.active()) { PhonePerf.record("recents_abandoned"); return@ensureBackgroundThread }
            // A retained history index may be older than the short raw proof window.
            // Revalidate just the contributing public owners (typically the visible
            // page, not the whole rich phonebook) before showing their warm labels.
            val covered = HashSet<Long>()
            var subsetProvedAt = 0L
            var warmFailed = false
            var retainedRosterProvedAt = 0L
            fun authorizedWarm(rows: List<RecentCall>, visibility: Visibility): PhoneContactsIndex.Snapshot? {
                if (warm == null || warmFailed || !request.active()) return null
                val now = android.os.SystemClock.elapsedRealtime()
                if (warm.roster != null) {
                    if (visibility.privateContacts.isNotEmpty() ||
                        visibility.privateStatus !in setOf(PrivateContactsStatus.READY, PrivateContactsStatus.ABSENT) ||
                        !PhoneContactsIndex.isCurrent(context, warm.snapshot)) return null
                    if (!PublicWarmLease(warm.snapshot.generation, retainedRosterProvedAt).active(now, PhoneContactsIndex.currentGeneration())) {
                        if (!PhoneContactsIndex.proveRetainedHistory(context, warm)) {
                            warmFailed = true
                            return null
                        }
                        retainedRosterProvedAt = android.os.SystemClock.elapsedRealtime()
                    }
                    return warm.snapshot.takeIf { PhoneContactsIndex.isCurrent(context, it) && request.active() }
                }
                val current = currentCallers(warm.snapshot, visibility) ?: return null
                val fullProofFresh = PublicWarmLease(current.generation, warm.provedAt)
                    .active(now, PhoneContactsIndex.currentGeneration())
                // Companion opt-in was checked by currentCallers. If this snapshot also
                // contains Phone-local private rows, inspect the actual contributing owners
                // even during the fast lease, since the companion never authorized them.
                if (fullProofFresh && !current.hasPhoneLocalPrivate) return current
                // Limit the proof to unique label owners (not one repeated copy per
                // call). Exceptionally huge ambiguity falls back to the normal shared
                // index read; no unbounded label-owner accumulation on 20k calls.
                val numbers = HashSet<String>()
                val owners = java.util.IdentityHashMap<Contact, Boolean>()
                for (call in rows) {
                    if (call.isUnknownNumber || !numbers.add(call.phoneNumber)) continue
                    for (owner in current.callers.labelOwners(call.phoneNumber)) {
                        owners[owner] = true
                        if (owners.size > 1_000) return null
                    }
                }
                // Private companion identities are independently proved by the fresh
                // visibility snapshot. Do not use unverified Phone-local private rows.
                if (owners.keys.any { it.isPrivate() && current.privateRows.none { row -> row === it } }) return null
                if (fullProofFresh) return current
                val public = owners.keys.filterNot { it.isPrivate() }.distinctBy { it.rawId }
                val ids = public.mapTo(HashSet()) { it.rawId.toLong() }
                if (covered.containsAll(ids) &&
                    PublicWarmLease(current.generation, subsetProvedAt).active(now, PhoneContactsIndex.currentGeneration()))
                    return current
                val expected = warm.publicProof.filterKeys { it in ids }
                val proof = runCatching { context.publicRawProof(public) }.getOrNull()
                if (expected.size != ids.size || proof != expected) {
                    warmFailed = true
                    PhoneContactsIndex.invalidateIfCurrent(current.generation)
                    return null
                }
                covered.clear()
                covered.addAll(ids)
                subsetProvedAt = android.os.SystemClock.elapsedRealtime()
                return current.takeIf { PhoneContactsIndex.isCurrent(context, it) && request.active() }
            }
            val found = runCatching {
                check(context.hasPermission(PERMISSION_READ_CALL_LOG))
                synchronized(CallArchive.providerAndArchiveLock) {
                    // At lock admission no page has been read for this screen yet.
                    if (!request.active()) { PhonePerf.record("recents_abandoned"); return@ensureBackgroundThread }
                    Trace.beginSection("Phone.history.provider")
                    val (rows, projected, visibility) = try {
                        val fresh = privacy()
                        // A private-label reproof still needs fresh visibility, but
                        // unchanged observer-proved call membership needs no SQL scan.
                        val reused = reuse?.takeIf { RecentsCache.same(it.stamp) &&
                            it.isDefaultDialer == fresh.isDefaultDialer }
                        val next = if (reused != null) {
                            PhonePerf.record("recents_relabel_cached")
                            reused.rows.filter { allowed(it, fresh) }
                        } else {
                            PhonePerf.record("recents_provider_read")
                            providerRows(limit.coerceIn(1, MAX_HISTORY_READ), before) { allowed(it, fresh) }
                        }
                        val raw = CallHistoryPolicy.privacyPage(prefix, next, { allowed(it, fresh) }, ::unlabelled)
                        Triple(next, raw, fresh)
                    } finally { Trace.endSection() }
                    val reusedMembership = reuse != null && RecentsCache.same(reuse.stamp) &&
                        reuse.isDefaultDialer == visibility.isDefaultDialer
                    val count = if (reusedMembership && reuse!!.more) limit else rows.size
                    if (reusedMembership && freshSnapshot != null) {
                        currentCallers(freshSnapshot, visibility)?.let { current ->
                            val namedRows = named(projected, current.callers)
                            if (request.active()) complete(Result.success(RecentPage(namedRows, count,
                                current.generation, retainable(namedRows, current, visibility))))
                            return@ensureBackgroundThread
                        }
                    }
                    val safe = RecentPage(projected, count, requestGeneration)
                    if (early != null && request.active()) {
                        Trace.beginSection("Phone.history.warm_labels")
                        try {
                            val current = authorizedWarm(projected, visibility)
                            val namedRows = current?.let { named(projected, it.callers) }
                                ?: RecentsCache.labelRows(context, cacheStamp, sourceRevision, projected)
                            // Keep the base Page strictly unlabelled. If authorization disappears
                            // before final enrichment, no warm name can become its fallback.
                            if (request.active()) {
                                PhonePerf.record(if (current != null) "recents_warm_publish" else "recents_raw_publish")
                                early(safe.copy(rows = namedRows))
                            }
                        } finally { Trace.endSection() }
                    }
                    Trace.beginSection("Phone.history.archive")
                    try { if (reuse == null || !RecentsCache.same(reuse.stamp) ||
                            reuse.isDefaultDialer != visibility.isDefaultDialer)
                            runCatching { CallArchive.get(context).preserve(rows, ::exactNumber) } }
                    finally { Trace.endSection() }
                    safe
                }
            }
            if (!request.active()) { PhonePerf.record("recents_abandoned"); return@ensureBackgroundThread }
            val page = found.getOrElse { complete(Result.failure(it)); return@ensureBackgroundThread }
            if (!context.hasPermission(PERMISSION_READ_CONTACTS)) {
                complete(Result.success(page))
                return@ensureBackgroundThread
            }
            // Usually Main has already kept the current caller index warm. A second
            // freshly read visibility snapshot can authorize that same retained index
            // for final labels without queuing another full/shared contact load.
            if (warm != null && warm.roster == null && PhoneContactsIndex.isCurrent(context, warm.snapshot) && request.active()) {
                val warmFinal = runCatching {
                    check(context.hasPermission(PERMISSION_READ_CALL_LOG))
                    val visibility = privacy()
                    val rows = page.rows.filter { allowed(it, visibility) }
                    val current = authorizedWarm(rows, visibility) ?: return@runCatching null
                    val namedRows = named(rows, current.callers)
                    RecentPage(namedRows, page.newCount, current.generation,
                        retainable(namedRows, current, visibility))
                }
                val finalPage = warmFinal.getOrNull()
                if (!request.active()) { PhonePerf.record("recents_abandoned"); return@ensureBackgroundThread }
                if (warmFinal.isFailure) {
                    complete(Result.failure(warmFinal.exceptionOrNull()!!))
                    return@ensureBackgroundThread
                }
                if (finalPage != null) {
                    PhonePerf.record("recents_warm_final")
                    complete(Result.success(finalPage))
                    return@ensureBackgroundThread
                }
            }
            if (!request.active()) { PhonePerf.record("recents_abandoned"); return@ensureBackgroundThread }
            PhoneContactsIndex.load(context, request, request::active) { snapshot ->
                val projectionGeneration = PhoneContactsIndex.currentGeneration()
                ensureBackgroundThread {
                    if (!request.active()) { PhonePerf.record("recents_abandoned"); return@ensureBackgroundThread }
                    Trace.beginSection("Phone.history.names")
                    val enriched = try {
                        runCatching {
                            check(context.hasPermission(PERMISSION_READ_CALL_LOG))
                            val visibility = privacy()
                            val rows = page.rows.filter { allowed(it, visibility) }
                            val current = currentCallers(snapshot, visibility)
                            val namedRows = current?.let { named(rows, it.callers) } ?: rows
                            RecentPage(namedRows, page.newCount, projectionGeneration,
                                current?.let { retainable(namedRows, it, visibility) })
                        }
                    } finally { Trace.endSection() }
                    if (request.active()) complete(enriched) else PhonePerf.record("recents_abandoned")
                }
            }
        }
    }

    private fun unlabelled(call: RecentCall): RecentCall =
        if (call.isUnknownNumber) call.copy(photoUri = "", specificNumber = "", specificType = "")
        else call.copy(name = call.phoneNumber, photoUri = "", specificNumber = "", specificType = "")

    /** The private notification preview reads only; it does not update the local archive or mark calls as read. */
    fun readMissedPreview(callback: (Result<List<RecentCall>>) -> Unit) {
        ensureBackgroundThread {
            callback(runCatching {
                check(context.hasPermission(PERMISSION_READ_CALL_LOG))
                synchronized(CallArchive.providerAndArchiveLock) {
                    val visibility = privacy()
                    providerRows(QUERY_LIMIT) { isMissedHistoryType(it.type) && allowed(it, visibility) }.map(::unlabelled)
                }
            })
        }
    }

    private fun named(calls: List<RecentCall>, callers: CallerNames): List<RecentCall> {
        val matches = HashMap<String, CallerNames.Match>()
        return calls.map { call ->
            if (call.isUnknownNumber) return@map call
            val result = matches.getOrPut(call.phoneNumber) { callers.match(call.phoneNumber) }
            val name = result.name ?: return@map call
            val match = result.contact ?: return@map call.copy(name = name, photoUri = "")
            val entry = result.entry
            call.copy(
                name = name,
                photoUri = match.photoUri,
                specificNumber = entry?.value.orEmpty(),
                specificType = entry?.let { context.getPhoneNumberTypeText(it.type, it.label) }.orEmpty()
            )
        }
    }

    fun getGroupedRecentCalls(
        previousRecents: List<RecentCall> = emptyList(),
        queryLimit: Int = QUERY_LIMIT,
        onUnavailable: (() -> Unit)? = null,
        callback: (List<RecentCall>) -> Unit,
    ) = getRecentCalls(previousRecents, queryLimit, onUnavailable) { callback(groupSubsequentCalls(it)) }

    fun groupSubsequentCalls(calls: List<RecentCall>): List<RecentCall> {
        val groups = ArrayList<MutableList<RecentCall>>()
        val keys = HashMap<String, String?>()
        fun key(number: String) = keys.getOrPut(number) { exactNumber(number) }
        for (call in calls) {
            val last = groups.lastOrNull()?.firstOrNull()
            val a = last?.historyIdentity as? HistoryIdentity.Live
            val b = call.historyIdentity as? HistoryIdentity.Live
            val number = key(call.phoneNumber)
            if (last != null && a != null && b != null && !last.isUnknownNumber && !call.isUnknownNumber &&
                last.dayCode == call.dayCode && a.accountComponent == b.accountComponent &&
                a.accountId == b.accountId && !a.accountId.isNullOrBlank() &&
                number != null && key(last.phoneNumber) == number
            ) {
                groups.last().add(call)
            } else {
                groups.add(arrayListOf(call))
            }
        }
        return groups.map { if (it.size == 1) it.first() else it.first().copy(groupedCalls = it) }
    }

    /** Number history is read-only until the user explicitly invokes a delete.
     * Scan provider pages in large chunks, normalize only unique numbers, build and
     * preserve only exact matches, and use the indexed archive query. Opening this
     * surface never loads/names thousands of unrelated calls or waits for a
     * phonebook rebuild. A missing/currently unproved label is just the number. */
    internal fun loadNumberHistory(number: String, limit: Int,
        warm: PhoneContactsIndex.RetainedHistory?, callback: (List<RecentCall>?) -> Unit) {
        ensureBackgroundThread {
            val result = runCatching {
                check(context.hasPermission(PERMISSION_READ_CALL_LOG))
                val selected = exactNumber(number) ?: return@runCatching emptyList<RecentCall>()
                val rows = synchronized(CallArchive.providerAndArchiveLock) {
                    val visibility = privacy()
                    val live = providerRows(MAX_HISTORY_READ, selectedKey = selected) { allowed(it, visibility) }
                    // Only the requested number's calls are relevant to this read.
                    // Normal history paging keeps preserving its own live rows.
                    runCatching { CallArchive.get(context).preserve(live, ::exactNumber) }
                    // Reuse a verified label only while it is valid. The title already
                    // identifies the selected number; a numeric row is the safe fallback.
                    val snapshot = warm?.takeIf { it.roster == null &&
                        PublicWarmLease(it.snapshot.generation, it.provedAt).active(
                            android.os.SystemClock.elapsedRealtime(), PhoneContactsIndex.currentGeneration()) &&
                        !it.snapshot.hasPhoneLocalPrivate }?.let { currentCallers(it.snapshot, visibility) }
                    val merged = mergeHistory(live, selected, limit, 0, visibility, snapshot)
                    if (snapshot != null && !PhoneContactsIndex.isCurrent(context, snapshot)) merged.map(::unlabelled)
                    else merged
                }
                check(context.hasPermission(PERMISSION_READ_CALL_LOG))
                PhonePerf.record("number_history_exact")
                rows
            }.getOrNull()
            callback(result)
        }
    }

    /** All UI/archive routes share the same permission and privacy filtering. */
    fun mergedHistory(logCalls: List<RecentCall>, number: String? = null, limit: Int = 1_000,
        offset: Int = 0): List<RecentCall> {
        if (!context.hasPermission(PERMISSION_READ_CALL_LOG)) return emptyList()
        val selectedKey = number?.let(::exactNumber)
        if (number != null && selectedKey == null) return emptyList()
        val visibility = privacy()
        return mergeHistory(logCalls, selectedKey, limit, offset, visibility,
            currentCallers(latestSnapshot?.get(), visibility))
    }

    private fun mergeHistory(logCalls: List<RecentCall>, selectedKey: String?, limit: Int, offset: Int,
        visibility: Visibility, snapshot: PhoneContactsIndex.Snapshot?): List<RecentCall> {
        val selected = selectedKey?.let { ExactHistoryNumberMatcher(it, ::exactNumber) }
        val live = logCalls.filter { allowed(it, visibility) && (selected == null || selected.matches(it.phoneNumber)) }.map(::unlabelled)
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
            archive += page.filter { allowed(it, visibility) && liveKey(it) !in current }.map(::unlabelled)
            index += page.size
            if (page.size < PROVIDER_PAGE) break
        }
        // Stored historical labels are not current authorization. Re-project both lists
        // from a current caller index and the fresh provider opt-in, or show number only.
        val rows = live + archive
        val projected = snapshot?.let { named(rows, it.callers) } ?: rows
        return projected.sortedByDescending { it.startTS }.drop(offset).take(limit)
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
