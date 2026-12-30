package com.shomer.phone.helpers

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import android.telephony.TelephonyManager
import android.provider.ContactsContract
import android.telephony.PhoneNumberUtils
import com.shomer.phone.extensions.readShomerPrivateContacts
import com.shomer.phone.extensions.PrivateContactsRead
import com.shomer.phone.extensions.PrivateContactsStatus
import com.shomer.phone.extensions.shomerContactsUri
import com.shomer.phone.extensions.hasShomerContacts
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.extensions.normalizePhoneNumber
import org.fossify.commons.helpers.PERMISSION_READ_CONTACTS
import org.fossify.commons.helpers.SMT_PRIVATE
import org.fossify.commons.models.contacts.Contact
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException

/**
 * One in-process, bounded contact projection. No disk snapshot or tokenized private data.
 * Only the coordinator's main thread owns the cache/flight; callbacks always run on Main.
 * Consumer callbacks must still check their own screen/query generation.
 */
internal object PhoneContactsIndex {
    private const val MAX_CACHED_CONTACTS = 10_000
    private const val MAX_CACHED_NUMBERS = 40_000
    private const val MAX_ROSTER_ROWS = 20_000
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(1, 1, 15L, TimeUnit.SECONDS,
        ArrayBlockingQueue(1), ThreadPoolExecutor.AbortPolicy()).apply { allowCoreThreadTimeOut(true) }
    private data class Policy(val ignored: Set<String>, val merge: Boolean, val sorting: Int,
        val surnameFirst: Boolean, val locale: String, val permission: Boolean, val region: String)
    data class Entry(val contact: Contact, val privateProvider: Boolean)
    data class Snapshot(val generation: Long, val dialpad: DialpadLookup<Entry>, val publicDialpad: DialpadLookup<Entry>, val list: List<Entry>,
        val callers: CallerNames, val privateRows: List<Contact>, val privateStatus: PrivateContactsStatus,
        val hasPhoneLocalPrivate: Boolean)
    private data class PublicRows(val policy: Policy, val rows: List<Contact>,
        val proof: Map<Long, PublicContactOwner.LiveRaw>, val roster: PublicContactRoster?)
    private data class PublicRetention(val policy: Policy, val roster: PublicContactRoster, val snapshot: Snapshot)
    private data class Flight(@Volatile var generation: Long, val policy: Policy,
        val callbacks: LinkedHashMap<Any, (Snapshot?) -> Unit>, @Volatile var expired: Boolean = false)
    private val epoch = ContactProjectionEpoch()
    private val generation get() = epoch.generation
    private var publicRows: PublicRows? = null
    private var latest: Snapshot? = null
    private var publicRetention: PublicRetention? = null
    private var authorizedPublic: PublicRetention? = null
    private val publicListeners = LinkedHashSet<(WarmPublic) -> Unit>()
    private var publicProofAt = 0L
    private val regionAdmission = RegionRefreshAdmission()
    private var flight: Flight? = null
    @Volatile private var listening = false
    private var foreground = false
    @Volatile private var currentPolicy: Policy? = null
    sealed interface Change {
        data object SourceInvalidated : Change
        /** A supplied, already authorized replacement or a failed read. No new index read. */
        data class ProjectionReplaced(val snapshot: Snapshot?) : Change
    }
    private val listeners = LinkedHashSet<(Change) -> Unit>()
    private val notify = Runnable { listeners.toList().forEach { it(Change.SourceInvalidated) } }

    private fun currentRegion(context: Context): String = runCatching {
        val telephony = context.getSystemService(TelephonyManager::class.java)
        listOf(telephony?.simCountryIso, telephony?.networkCountryIso).joinToString(":") { it.orEmpty() }
    }.getOrDefault("")
    private fun policy(context: Context, region: String = currentPolicy?.region.orEmpty()): Policy = context.baseConfig.let {
        Policy(it.ignoredContactSources.toSet(), it.mergeDuplicateContacts, it.sorting,
            it.startNameWithSurname, Locale.getDefault().toLanguageTag(), context.hasPermission(PERMISSION_READ_CONTACTS), region)
    }

    fun install(context: Context) {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (listening) return
        listening = true
        val app = context.applicationContext
        val observedChange = Runnable { invalidate() }
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                RecentsCache.invalidateContacts()
                main.removeCallbacks(observedChange)
                main.post(observedChange)
            }
        }
        // Failure to observe a provider disables caching until a later load can register.
        listening = runCatching {
            app.contentResolver.registerContentObserver(ContactsContract.AUTHORITY_URI, true, observer)
        }.isSuccess
        runCatching { app.contentResolver.registerContentObserver(app.shomerContactsUri(), true, observer) }
    }

    fun addListener(listener: (Change) -> Unit) { listeners.add(listener) }
    fun removeListener(listener: (Change) -> Unit) { listeners.remove(listener) }
    fun addPublicListener(listener: (WarmPublic) -> Unit) { publicListeners.add(listener) }
    fun removePublicListener(listener: (WarmPublic) -> Unit) { publicListeners.remove(listener) }

    /** Revoke all display/action authority and release private payloads. Only the bounded,
     * unprivileged public projection survives; it must pass a fresh roster proof on return. */
    fun appStopped(context: Context) {
        check(Looper.myLooper() == Looper.getMainLooper())
        foreground = false
        epoch.suspendProjection()
        // Do not make the first keypad request after return wait behind a
        // now-obsolete companion/rich read. The bounded worker still owns any
        // in-progress provider call; its completion cannot cache or publish.
        flight?.let { stopped ->
            stopped.expired = true
            stopped.callbacks.clear()
        }
        flight = null
        latest?.dialpad?.clearQueryCache()
        latest?.publicDialpad?.clearQueryCache()
        publicRetention?.snapshot?.dialpad?.clearQueryCache()
        latest = null
        // Public rows and their immutable lookup can stay in process memory; a fresh
        // complete roster proof is required before either becomes authorized again.
        // Never keep Phone-local private rows or the companion payload across a stop.
        publicRows = publicRows?.takeIf { cached -> cached.rows.none { it.isPrivate() } }
        authorizedPublic = null
        publicProofAt = 0L
        if (currentPolicy != policy(context, currentRegion(context))) {
            epoch.invalidate()
            RecentsCache.invalidateContacts()
            publicRetention = null
            publicRows = null
        }
        if (publicRetention != null) PhonePerf.record("index_public_retained_background")
        main.removeCallbacks(notify)
    }

    fun appStarted(context: Context, prewarm: Boolean) {
        foreground = true
        if (prewarm && latest == null) load(context, PREWARM_OWNER, { foreground }) { }
    }

    private val PREWARM_OWNER = Any()

    /** Drop projections and fence every outstanding callback before scheduling one UI reload. */
    fun invalidate() {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { invalidate() }; return }
        epoch.invalidate()
        RecentsCache.invalidateContacts()
        publicRows = null
        latest = null
        publicRetention = null
        authorizedPublic = null
        publicProofAt = 0L
        main.removeCallbacks(notify)
        // Clearing action authority is immediate via isCurrent(). UI reload coalesces bursts.
        main.post(notify)
    }

    /** An expired background worker must not revoke a newer already-authorized result. */
    fun invalidateIfCurrent(expectedGeneration: Long) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { invalidateIfCurrent(expectedGeneration) }
        } else if (generation == expectedGeneration) invalidate()
    }

    fun isPolicyCurrent(context: Context, expectedGeneration: Long): Boolean =
        expectedGeneration == generation && currentPolicy == policy(context)
    fun isCurrent(context: Context, snapshot: Snapshot?): Boolean =
        snapshot != null && isPolicyCurrent(context, snapshot.generation)

    // Recheck telephony region at a worker boundary before reusing a history projection;
    // never make a SIM/network Binder query for each UI frame/publish.
    fun regionMatchesCurrent(context: Context): Boolean = currentPolicy?.region == currentRegion(context)

    fun sourceRevision(): Long = epoch.source
    /** Display cache requires a live public observer and unchanged source policy.
     * Its public labels do not grant any action/recipient authority. */
    internal fun historyRetentionAllowed(context: Context): Boolean =
        listening && currentPolicy == policy(context)

    internal fun historyHasPublicProof(context: Context): Boolean =
        publicRetention?.policy == policy(context) && historyRetentionAllowed(context)

    fun currentGeneration(): Long = epoch.generation

    /** Only a currently authorized bounded index is eligible for a warm history page.
     * The worker must still prove fresh private/blocked visibility before naming any row. */
    fun currentRetainedSnapshot(context: Context): Snapshot? {
        check(Looper.myLooper() == Looper.getMainLooper())
        return latest?.takeIf { listening && isCurrent(context, it) }
    }

    data class RetainedHistory(val snapshot: Snapshot,
        val publicProof: Map<Long, PublicContactOwner.LiveRaw>, val provedAt: Long, val roster: PublicContactRoster? = null)

    fun currentRetainedHistory(context: Context): RetainedHistory? {
        currentRetainedSnapshot(context)?.let { return RetainedHistory(it, publicRows?.proof.orEmpty(), publicProofAt) }
        // Before foreground prewarm completes, history may use the retained public
        // index only after a fresh complete roster and a readable empty companion
        // visibility read. No background private payload is retained.
        val retained = publicRetention?.takeIf {
            listening && it.policy == policy(context) && !it.snapshot.hasPhoneLocalPrivate
        } ?: return null
        return RetainedHistory(retained.snapshot.copy(generation = generation), retained.roster.rows, 0L, retained.roster)
    }

    internal fun proveRetainedHistory(context: Context, retained: RetainedHistory): Boolean {
        val expected = retained.roster ?: return false
        return isCurrent(context, retained.snapshot) && regionMatchesCurrent(context) &&
            runCatching { context.publicContactRoster(MAX_ROSTER_ROWS, policy(context).ignored) == expected }.getOrDefault(false) &&
            isCurrent(context, retained.snapshot)
    }

    /** A selected public row can require its exact indexed version/account type too.
     * Oversize/unretained projections still receive the strict fresh raw/data query. */
    data class ActionRawProof(val retained: Boolean, val row: PublicContactOwner.LiveRaw?)
    fun currentPublicRawProof(context: Context, owner: PublicContactOwner): ActionRawProof {
        val verified = authorizedPublic?.takeIf { isCurrent(context, it.snapshot) }
        if (currentRetainedSnapshot(context) == null && verified == null) return ActionRawProof(false, null)
        return ActionRawProof(true, (publicRows?.proof?.get(owner.rawId) ?: verified?.roster?.rows?.get(owner.rawId))?.takeIf {
            owner.accepts(it, policy(context).ignored)
        })
    }

    /** A fixed, monotonic lease; a later proof cannot silently extend a previously
     * supplied provisional projection. Private rows always wait for the fresh read. */
    data class WarmPublic(val snapshot: Snapshot, val lease: PublicWarmLease)
    fun recentPublicDialpadSnapshot(context: Context): WarmPublic? {
        val snapshot = currentRetainedSnapshot(context)
            ?: authorizedPublic?.snapshot?.takeIf { listening && isCurrent(context, it) } ?: return null
        val lease = PublicWarmLease(snapshot.generation, publicProofAt)
        return WarmPublic(snapshot, lease).takeIf { lease.active(SystemClock.elapsedRealtime(), generation) }
    }

    fun prepare(context: Context): Long {
        check(Looper.myLooper() == Looper.getMainLooper())
        val app = context.applicationContext
        install(app)
        val wanted = policy(app, currentRegion(app))
        if (currentPolicy != wanted) {
            Contact.sorting = wanted.sorting
            epoch.invalidate()
            RecentsCache.invalidateContacts()
            currentPolicy = wanted
            publicRows = null
            latest = null
            publicRetention = null
            authorizedPublic = null
            publicProofAt = 0L
        }
        return generation
    }

    fun load(context: Context, owner: Any? = null, callback: (Snapshot?) -> Unit) =
        load(context, owner, { true }, callback)

    fun load(context: Context, owner: Any?, needed: () -> Boolean, callback: (Snapshot?) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { load(context.applicationContext, owner, needed, callback) }
            return
        }
        if (!needed()) return
        // A changing network/region must never create a self-sustaining chain of
        // failed projection re-admissions. One immediate retry then short fail-closed
        // cooldown; a later explicit/source request can retry normally.
        if (!regionAdmission.canLoad(SystemClock.elapsedRealtime())) { callback(null); return }
        val callbackKey = owner ?: callback
        val app = context.applicationContext
        val existing = flight
        // Within the same foreground app, an already proved *public-only* projection
        // is usable immediately. A newly installed companion or a private row always
        // takes the fresh provider path, as does an expired public proof.
        val hot = latest
        if (existing == null && foreground && listening && hot != null && isCurrent(app, hot) &&
            hot.privateStatus == PrivateContactsStatus.ABSENT && !hot.hasPhoneLocalPrivate && regionMatchesCurrent(app) &&
            PublicWarmLease(hot.generation, publicProofAt).active(SystemClock.elapsedRealtime(), generation) &&
            !runCatching { app.hasShomerContacts() }.getOrDefault(true)) {
            // Every successful delivery has the same asynchronous lifecycle
            // boundary as a provider flight. In particular, an Activity calling
            // load() from onResume is not yet RESUMED; inline delivery would
            // be discarded, leaving only an expiring provisional public result.
            val provedAt = publicProofAt
            main.post {
                if (!needed()) return@post
                if (foreground && listening && latest === hot && isCurrent(app, hot) &&
                    PublicWarmLease(hot.generation, provedAt).active(SystemClock.elapsedRealtime(), generation) &&
                    regionMatchesCurrent(app) &&
                    !runCatching { app.hasShomerContacts() }.getOrDefault(true)) {
                    PhonePerf.record("index_hot_reuse")
                    callback(hot)
                } else load(app, owner, needed, callback)
            }
            return
        }
        // A matching admitted flight has already checked region at its request boundary.
        // Coalesce Main/Contacts/Recents without repeated telephony Binder calls.
        if (existing != null && existing.generation == generation && existing.policy == policy(app)) {
            existing.callbacks[callbackKey] = { if (needed()) callback(it) }
            return
        }
        prepare(app)
        val wanted = policy(app)
        if (!wanted.permission) { callback(null); return }
        if (existing != null && existing.generation == generation && existing.policy == wanted) {
            existing.callbacks[callbackKey] = { if (needed()) callback(it) }
            return
        }
        // One active provider read. New callers after an invalidation wait for it to finish.
        if (existing != null) {
            existing.callbacks[callbackKey] = { load(app, owner, needed, callback) }
            return
        }
        val request = Flight(generation, wanted, linkedMapOf(callbackKey to { snapshot: Snapshot? -> if (needed()) callback(snapshot) }))
        flight = request
        val timeout = Runnable {
            if (flight === request) {
                flight = null
                request.expired = true
                finish(request, null, null, null, null, 0L, app)
            }
        }
        main.postDelayed(timeout, 30_000L)
        val prior = latest
        val ready = publicRows?.takeIf { it.policy == wanted }
        val retention = publicRetention?.takeIf { it.policy == wanted && listening }
        fun publishPublic(retained: PublicRetention, provedAt: Long, retainedReentry: Boolean = false) {
            main.post {
                if (flight !== request || request.expired || generation != request.generation ||
                    policy(app, currentRegion(app)) != wanted || !listening || !foreground) return@post
                // Repeated proofs from the same flight do not reset the active
                // query or its fixed lease; a later full result replaces it normally.
                if (authorizedPublic?.let { it.snapshot.generation == generation && it.roster == retained.roster } == true)
                    return@post
                val authorized = retained.copy(snapshot = retained.snapshot.copy(generation = generation))
                publicRetention = authorized
                authorizedPublic = authorized
                publicProofAt = provedAt
                if (latest == null) recentPublicDialpadSnapshot(app)?.let { warm ->
                    epoch.complete(request.generation, available = true, sameSnapshot = true)
                    if (retainedReentry) PhonePerf.record("index_public_retained")
                    publicListeners.toList().forEach { it(warm) }
                }
            }
        }
        fun complete(rows: List<Contact>?, fromCache: Boolean, before: PublicContactRoster?, exactProofAt: Long? = null) {
            if (request.expired) return
            try { worker.execute {
                if (request.expired) return@execute
                Trace.beginSection("Phone.contacts.raw_proof")
                // A cached, exact roster already proves unmodified public input. For a
                // cold rich read, compare before/after rosters. Derive the same raw
                // identity fields from the bulk roster rather than making one Binder
                // query per 400 contacts in addition to querying every raw row.
                val roster = try {
                    if (fromCache && ready != null && before != null && before == ready.roster) before
                    else runCatching { app.publicContactRoster(MAX_ROSTER_ROWS, wanted.ignored) }.getOrNull()
                } finally { Trace.endSection() }
                val proof = rows?.let { candidates ->
                    if (roster != null) {
                        val ids = candidates.asSequence().filterNot { it.isPrivate() }.map { it.rawId.toLong() }.toHashSet()
                        roster.rows.filterKeys { it in ids }
                    } else runCatching { app.publicRawProof(candidates) }.getOrNull()
                }
                val proofCompletedAt = exactProofAt ?: SystemClock.elapsedRealtime()
                if (request.expired) return@execute
                if (fromCache && ready != null && (proof != ready.proof || roster == null || roster != ready.roster)) {
                    // A missed provider notification must not leave a ghost row visible.
                    // Revoke the old generation and make one rich provider read. Active
                    // consumers join this existing flight rather than each starting a read.
                    main.post {
                        if (flight !== request || request.expired) return@post
                        if (generation != request.generation || policy(app) != wanted) {
                            main.removeCallbacks(timeout)
                            flight = null
                            finish(request, null, null, null, null, 0L, app)
                            return@post
                        }
                        epoch.invalidate()
                        RecentsCache.invalidateContacts()
                        publicRows = null
                        latest = null
                        publicRetention = null
                        authorizedPublic = null
                        publicProofAt = 0L
                        request.generation = generation
                        main.removeCallbacks(notify)
                        listeners.toList().forEach { it(Change.SourceInvalidated) }
                        try {
                            app.getIndexedContacts { complete(it, false, roster) }
                        } catch (_: Exception) { complete(null, false, roster) }
                    }
                    return@execute
                }
                // The retained rows were already deduplicated, sorted and validated. Exact
                // unchanged proof needs no second rich sort/filter or object reconstruction.
                val stableRoster = roster != null && before == roster && proof != null &&
                    roster.matchesIndexedRows(proof, wanted.ignored)
                val verified = if (rows != null && proof != null &&
                    (before == null || stableRoster)) {
                    if (fromCache && ready != null && ready.proof == proof) ready.rows
                    else runCatching { visiblePublicRows(rows, proof, wanted.ignored) }.getOrNull()
                } else null
                // Build or reuse only public entries independently of local/companion-private
                // data. Never let a private duplicate/groups merge enter retained public memory.
                val public = if (verified != null && stableRoster && roster != null &&
                    currentRegion(app) == wanted.region && listening) runCatching {
                    retention?.takeIf { it.roster == roster } ?: run {
                        val plain = verified.filterNot { it.isPrivate() }
                        if (plain.size > MAX_CACHED_CONTACTS || plain.sumOf { it.phoneNumbers.size } > MAX_CACHED_NUMBERS)
                            return@runCatching null
                        val display = if (wanted.merge)
                            LocalContactSource.shown(plain.map { it.copy(groups = ArrayList(it.groups)) },
                                plain.mapTo(HashSet()) { it.source }, true, true) else plain
                        val entries = display.map { Entry(it, false) }
                        val lookup = buildLookup(entries)
                        PublicRetention(wanted, roster, Snapshot(request.generation, lookup, lookup, entries,
                            RecentsHelper(app).callerNames(plain), emptyList(), PrivateContactsStatus.READY, verified.any { it.isPrivate() }))
                    }
                }.getOrNull() else null
                if (public != null) publishPublic(public, proofCompletedAt)
                Trace.beginSection("Phone.contacts.index")
                val result = runCatching {
                    if (verified == null || request.expired) return@runCatching null
                    // Never reuse a companion result without asking the real sharing provider again.
                    // Older Contacts versions do not publish private-data change notifications.
                    val privateRead = if (SMT_PRIVATE in wanted.ignored) PrivateContactsRead(emptyList(), PrivateContactsStatus.READY)
                    else app.readShomerPrivateContacts()
                    val privateRows = privateRead.contacts
                    if (fromCache && ready != null && prior != null && prior.privateRows == privateRows &&
                        prior.privateStatus == privateRead.status) {
                        PhonePerf.record("index_reuse")
                        return@runCatching prior
                    }
                    val visiblePrivate = if (SMT_PRIVATE in wanted.ignored) emptyList() else privateRows
                    val unmerged = verified
                    val display = if (wanted.merge)
                        LocalContactSource.shown(unmerged.map { it.copy(groups = ArrayList(it.groups)) },
                            unmerged.mapTo(HashSet()) { it.source }, true, true)
                    else unmerged
                    val entries = (display.map { Entry(it, false) } + visiblePrivate.map { Entry(it, true) })
                        .sortedBy { it.contact }
                    PhonePerf.record("index_build")
                    val lookup = if (entries.all { !it.privateProvider && !it.contact.isPrivate() } &&
                        public != null && entries == public.snapshot.list) public.snapshot.dialpad else buildLookup(entries)
                    val publicLookup = public?.snapshot?.dialpad ?: buildLookup(entries.filter {
                        !it.privateProvider && !it.contact.isPrivate()
                    })
                    Snapshot(request.generation, lookup, publicLookup, entries,
                        RecentsHelper(app).callerNames(unmerged + visiblePrivate), privateRows, privateRead.status,
                        unmerged.any { it.isPrivate() })
                }.getOrNull()
                Trace.endSection()
                // Promotion from public-only to full is not a replacement of
                // an already authorized public recipient when the exact lookup
                // and complete public recipient values remain unchanged. A
                // private duplicate can suppress a public row, so compare the
                // actual full public recipients, not merely the separate lookup.
                val publicPromotion = public != null && result != null &&
                    result.publicDialpad === public.snapshot.publicDialpad &&
                    publicPromotionMatches(public.snapshot.list.map { it.recipientIdentity() },
                        result.list.filter { !it.privateProvider && !it.contact.isPrivate() }
                            .map { it.recipientIdentity() })
                val regionStillCurrent = currentRegion(app) == wanted.region
                main.post {
                    if (flight !== request) return@post
                    main.removeCallbacks(timeout)
                    flight = null
                    if (!regionStillCurrent && generation == request.generation && currentPolicy == wanted) {
                        // A coalesced flight may have started before a network/SIM country
                        // change. Confirm at this rare boundary, revoke old aliases, and let
                        // current consumers re-admit under the new region.
                        val reAdmit = regionAdmission.mismatch(SystemClock.elapsedRealtime())
                        val beforeRegion = generation
                        prepare(app)
                        if (generation == beforeRegion) {
                            // Even a transient change during normalization isn't proof of
                            // the old region. Fail closed once and rebuild the active view.
                            epoch.invalidate()
                            RecentsCache.invalidateContacts()
                            publicRows = null
                            latest = null
                            publicRetention = null
                            authorizedPublic = null
                            publicProofAt = 0L
                        }
                        main.removeCallbacks(notify)
                        listeners.toList().forEach {
                            it(if (reAdmit) Change.SourceInvalidated else Change.ProjectionReplaced(null))
                        }
                        finish(request, null, null, null, null, 0L, app)
                    } else {
                        finish(request, result, prior, verified, proof, proofCompletedAt, app,
                            roster.takeIf { stableRoster }, publicPromotion)
                    }
                }
            } } catch (_: RejectedExecutionException) {
                main.post {
                    if (flight === request) {
                        main.removeCallbacks(timeout)
                        flight = null
                        finish(request, null, null, null, null, 0L, app)
                    }
                }
            }
        }
        // During ordinary in-app navigation, reuse the original short public proof
        // before it expires, then still read companion opt-in/data afresh below.
        // The reused timestamp must never renew the proof's lease.
        val priorProofAt = publicProofAt
        if (foreground && prior != null && ready?.roster != null && !prior.hasPhoneLocalPrivate &&
            PublicWarmLease(prior.generation, priorProofAt).active(SystemClock.elapsedRealtime(), generation)) {
            PhonePerf.record("index_public_proof_reuse")
            complete(ready.rows, true, ready.roster, priorProofAt)
            return
        }
        // A return after a true stop must not publish even a public label until the
        // complete roster has been freshly proved. Start this metadata-only read first,
        // not after a rich provider or private companion query.
        try { worker.execute {
            if (request.expired) return@execute
            val before = runCatching { app.publicContactRoster(MAX_ROSTER_ROWS, wanted.ignored) }.getOrNull()
            val provedAt = SystemClock.elapsedRealtime()
            if (retention != null && retention.roster == before && currentRegion(app) == wanted.region) {
                publishPublic(retention, provedAt, retainedReentry = true)
            }
            main.post {
                if (flight !== request || request.expired) return@post
                if (generation != request.generation || policy(app) != wanted) {
                    main.removeCallbacks(timeout)
                    flight = null
                    finish(request, null, null, null, null, 0L, app)
                } else if (ready != null) complete(ready.rows, true, before)
                else try {
                    app.getIndexedContacts { complete(it, false, before) }
                } catch (_: Exception) { complete(null, false, before) }
            }
        } } catch (_: RejectedExecutionException) {
            main.removeCallbacks(timeout)
            flight = null
            finish(request, null, null, null, null, 0L, app)
        }
    }

    private fun buildLookup(entries: List<Entry>): DialpadLookup<Entry> =
        DialpadLookup(entries.map { entry ->
            val contact = entry.contact
            DialpadLookup.Row(entry, listOf(contact.getNameToDisplay(), contact.name, contact.nickname)
                .map(DialpadNameKeys::digits).filter(String::isNotEmpty).distinct(),
                contact.phoneNumbers.map { DialpadLookup.Phone(it.value, it.normalizedNumber, it.value.normalizePhoneNumber()) })
        }, PhoneNumberUtils::compare)
    private fun Entry.recipientIdentity() = DialpadRecipient(privateProvider, contact.source,
        contact.rawId, contact.contactId, contact.getNameToDisplay(),
        contact.phoneNumbers.map { DialpadRecipient.Number(it.value, it.normalizedNumber, it.type, it.label) })

    private fun finish(request: Flight, result: Snapshot?, prior: Snapshot?, rows: List<Contact>?,
        proof: Map<Long, PublicContactOwner.LiveRaw>?, proofCompletedAt: Long, app: Context,
        roster: PublicContactRoster? = null, publicPromotion: Boolean = false) {
        // A stale flight cannot revoke a newer policy. A current timeout/failure can and must
        // revoke previously published data even when it exceeded the retention budget.
        val valid = generation == request.generation && policy(app) == request.policy
        val samePublicPromotion = prior == null && publicPromotion && result != null && roster != null &&
            authorizedPublic?.let { authorized ->
                authorized.snapshot.generation == request.generation && authorized.roster == roster &&
                    authorized.snapshot.publicDialpad === result.publicDialpad
            } == true
        val accepted = if (valid) epoch.complete(request.generation, result != null,
            result != null && (result === prior || samePublicPromotion)) else null
        val delivered = if (accepted != null && result != null) {
            if (result.generation == accepted.generation) result else result.copy(generation = accepted.generation)
        } else null
        if (accepted != null) {
            if (foreground && delivered != null && rows != null && proof != null && listening &&
                rows.size + delivered.privateRows.size <= MAX_CACHED_CONTACTS &&
                rows.sumOf { it.phoneNumbers.size } + delivered.privateRows.sumOf { it.phoneNumbers.size } <= MAX_CACHED_NUMBERS) {
                // Only the retained public IDs matter. Otherwise a known ghost removed
                // during the fresh read would make every subsequent warm proof differ.
                val retainedIds = rows.asSequence().filterNot { it.isPrivate() }.map { it.rawId.toLong() }.toHashSet()
                publicRows = if (rows.isNotEmpty() && roster != null) PublicRows(request.policy, rows,
                    proof.filterKeys { it in retainedIds }, roster) else null
                latest = delivered
                publicProofAt = proofCompletedAt
                PhonePerf.record("index_retained_full")
            } else {
                latest = null
                publicRows = null
                if (delivered == null && foreground) publicRetention = null
                authorizedPublic = null
                publicProofAt = 0L
            }
            // The full result now owns the generation (whether preserved or
            // advanced); a later resume must prefer the full snapshot and not
            // accidentally downgrade to an earlier provisional instance.
            authorizedPublic = null
            if (accepted.revokedPrevious) {
                // Notify before delivering request callbacks, with an already authorized result.
                // A failed or unretained result cannot cause listeners to immediately load again.
                listeners.toList().forEach { it(Change.ProjectionReplaced(delivered)) }
            }
        }
        request.callbacks.values.toList().forEach { it(delivered) }
    }

}

/** Screen adapters may mutate a Contact. The shared search projection is never handed over. */
internal fun Contact.phoneScreenCopy(): Contact = copy(
    phoneNumbers = ArrayList(phoneNumbers.map { it.copy() }),
    emails = ArrayList(emails), addresses = ArrayList(addresses),
    groups = ArrayList(groups), events = ArrayList(events),
    websites = ArrayList(websites), IMs = ArrayList(IMs),
)
