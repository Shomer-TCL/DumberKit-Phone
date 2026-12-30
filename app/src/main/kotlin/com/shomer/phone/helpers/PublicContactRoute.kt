package com.shomer.phone.helpers

import android.Manifest
import android.accounts.AccountManager
import android.content.ContentResolver
import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.shomer.phone.R
import com.shomer.phone.extensions.config
import com.shomer.phone.extensions.dumberKitContacts
import com.shomer.phone.extensions.startActivityOnTop
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.contacts.Contact
import java.util.WeakHashMap
import java.security.MessageDigest
import android.util.Base64

/** Raw IDs are meaningful only in their original Android provider namespace/aggregate. */
internal data class PublicContactOwner(
    val rawId: Long,
    val aggregateId: Long,
    val accountName: String,
    val phones: List<String>,
) {
    data class LiveRaw(val rawId: Long, val aggregateId: Long, val accountName: String,
        val accountType: String, val version: Long, val deleted: Boolean, val dataSet: String? = null) {
        val accountKey get() = "$accountName:$accountType"
    }

    fun accepts(raw: LiveRaw, ignored: Set<String>): Boolean =
        rawId > 0 && aggregateId > 0 && raw.rawId == rawId && raw.aggregateId == aggregateId &&
            raw.accountName == accountName && raw.version >= 0 && !raw.deleted && raw.accountKey !in ignored

    /** Commons indexes both StructuredName and Organization records, including contacts with no name row. */
    fun acceptsData(hasNameOrOrganization: Boolean, currentPhones: List<String>): Boolean =
        hasNameOrOrganization && phones.sorted() == currentPhones.sorted()

    fun soleMember(liveMembers: List<Long>) = liveMembers == listOf(rawId)
}

internal fun Contact.publicContactOwner() =
    PublicContactOwner(rawId.toLong(), contactId.toLong(), source, phoneNumbers.map { it.value })

/** Each public raw namespace/ID is presented at most once. Conflicting duplicate
 * records for the very same live raw ID are not silently resolved by name or number;
 * different raw IDs remain distinct even when displayed labels or numbers match. */
internal data class PublicContactCandidate<T>(val owner: PublicContactOwner, val displayName: String, val value: T)

internal fun <T : Any> verifiedPublicCandidates(candidates: List<PublicContactCandidate<T>>,
    proof: Map<Long, PublicContactOwner.LiveRaw>, ignored: Set<String>): List<T> =
    candidates.filter { candidate -> proof[candidate.owner.rawId]?.let { candidate.owner.accepts(it, ignored) } == true }
        .groupBy { it.owner.rawId }.values.mapNotNull { group ->
            val first = group.first()
            val identity = first.owner.copy(phones = first.owner.phones.sorted())
            first.value.takeIf {
                group.all { item -> item.owner.copy(phones = item.owner.phones.sorted()) == identity &&
                    item.displayName == first.displayName }
            }
        }

/** Exact public search-data proof. Only the row identity, version and digest
 * survive the cursor; never cache additional raw name or phone values. */
internal data class PublicSearchDataRevision(val rawId: Long, val mime: String,
    val version: Long, val digest: String)

/** Complete, bounded roster: additions/deletions, account/source changes and
 * raw Data revisions invalidate the retained index. */
internal data class PublicContactRoster(
    val sources: Set<String>, val rows: Map<Long, PublicContactOwner.LiveRaw>,
    val searchData: Map<Long, PublicSearchDataRevision> = emptyMap()
) {
    fun matchesIndexedRows(proof: Map<Long, PublicContactOwner.LiveRaw>, ignored: Set<String>): Boolean =
        proof.all { (id, row) ->
            row.accountKey in ignored || if (row.deleted) id !in rows else rows[id] == row
        }
}

internal fun Context.publicContactRoster(maxRows: Int, ignored: Set<String>): PublicContactRoster {
    check(canReadPublicContacts())
    // Commons 6.1.6 computes its source list from AccountManager/syncability
    // plus Groups, Settings and RawContacts. Its queryCursor may swallow a
    // provider exception, so use strict cursors over those exact inputs rather
    // than treating its partial source list as a successful warm proof.
    if (!baseConfig.wasLocalAccountInitialized) contactSourcesWithLocal()
    val sources = HashSet<String>()
    fun source(kind: String, accountName: String, accountType: String) {
        val key = "$accountName:$accountType"
        if (key !in ignored) {
            check(sources.size < maxRows || "$kind:$key" in sources)
            sources.add("$kind:$key")
        }
    }
    AccountManager.get(this).accounts.forEach { account ->
        if ("${account.name}:${account.type}" !in ignored) {
            val syncable = ContentResolver.getIsSyncable(account, ContactsContract.AUTHORITY)
            source("account:$syncable", account.name, account.type)
        }
    }
    listOf("groups" to ContactsContract.Groups.CONTENT_URI,
        "settings" to ContactsContract.Settings.CONTENT_URI).forEach { (kind, uri) ->
        checkNotNull(contentResolver.query(uri, arrayOf(RawContacts.ACCOUNT_NAME, RawContacts.ACCOUNT_TYPE),
            null, null, null)).use { cursor ->
            while (cursor.moveToNext()) source(kind, cursor.getString(0).orEmpty(), cursor.getString(1).orEmpty())
        }
    }
    val rows = HashMap<Long, PublicContactOwner.LiveRaw>()
    checkNotNull(contentResolver.query(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID, RawContacts.CONTACT_ID,
        RawContacts.ACCOUNT_NAME, RawContacts.ACCOUNT_TYPE, RawContacts.VERSION, RawContacts.DELETED, RawContacts.DATA_SET),
        null, null, null)).use { cursor ->
        while (cursor.moveToNext()) {
            val accountName = cursor.getString(2).orEmpty()
            val accountType = cursor.getString(3).orEmpty()
            if ("$accountName:$accountType" in ignored) continue
            source("raw", accountName, accountType)
            check(!cursor.isNull(5))
            if (cursor.getInt(5) != 0) continue
            check(rows.size < maxRows && !cursor.isNull(0) && !cursor.isNull(4))
            val id = cursor.getLong(0)
            check(id > 0 && id !in rows)
            rows[id] = PublicContactOwner.LiveRaw(id, if (cursor.isNull(1)) 0 else cursor.getLong(1),
                accountName, accountType, cursor.getLong(4), false, cursor.getString(6))
        }
    }
    // RawContacts.VERSION is not by itself an exact proof of the actual
    // search inputs across providers. Bind the retained lookup to the name,
    // organization, nickname and phone Data rows (including normalized phone).
    // The query contains only searchable/detail MIME kinds and the cursor's values for an
    // excluded raw ID are never read or retained. A failed/oversize proof
    // disables retention instead of admitting a partial roster.
    val searchData = HashMap<Long, PublicSearchDataRevision>()
    val searchKinds = arrayOf(CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
        CommonDataKinds.Organization.CONTENT_ITEM_TYPE, CommonDataKinds.Nickname.CONTENT_ITEM_TYPE,
        CommonDataKinds.Phone.CONTENT_ITEM_TYPE, CommonDataKinds.Email.CONTENT_ITEM_TYPE,
        CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE, CommonDataKinds.Im.CONTENT_ITEM_TYPE,
        CommonDataKinds.Event.CONTENT_ITEM_TYPE, CommonDataKinds.Note.CONTENT_ITEM_TYPE,
        CommonDataKinds.Website.CONTENT_ITEM_TYPE, CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE)
    val digest = MessageDigest.getInstance("SHA-256")
    checkNotNull(contentResolver.query(Data.CONTENT_URI,
        arrayOf(Data._ID, Data.RAW_CONTACT_ID, Data.DATA_VERSION, Data.MIMETYPE,
            Data.DATA1, Data.DATA2, Data.DATA3, Data.DATA4, Data.DATA5, Data.DATA6, Data.DATA7, Data.DATA8, Data.DATA9, Data.DATA10),
        "${Data.MIMETYPE} IN (${searchKinds.joinToString(",") { "?" }})", searchKinds, null)).use { cursor ->
        while (cursor.moveToNext()) {
            check(!cursor.isNull(1))
            val rawId = cursor.getLong(1)
            if (rawId !in rows) continue
            check(searchData.size < maxRows * 4 && !cursor.isNull(0) && !cursor.isNull(2))
            val id = cursor.getLong(0)
            val mime = checkNotNull(cursor.getString(3))
            check(id > 0 && id !in searchData && mime in searchKinds)
            digest.reset()
            for (column in 4..13) {
                val value = cursor.getString(column)
                // Length framing distinguishes null, empty, and different
                // field boundaries. Do not retain the bytes, only the digest.
                if (value == null) digest.update(0.toByte()) else {
                    check(value.length <= 8192)
                    val bytes = value.toByteArray(Charsets.UTF_8)
                    digest.update(1.toByte())
                    for (shift in 24 downTo 0 step 8) digest.update((bytes.size ushr shift).toByte())
                    digest.update(bytes)
                }
            }
            searchData[id] = PublicSearchDataRevision(rawId, mime, cursor.getLong(2),
                Base64.encodeToString(digest.digest(), Base64.NO_WRAP))
        }
    }
    check(canReadPublicContacts())
    return PublicContactRoster(sources, rows, searchData)
}

/** Narrow provider membership/version proof, never rich Data fields. Batch only requested
 * raw IDs to stay beneath SQLite bind limits and avoid touching unrelated account rows.
 * A missing row is an absent identity; a failed/unreadable cursor invalidates the flight. */
internal fun Context.publicRawProof(contacts: List<Contact>): Map<Long, PublicContactOwner.LiveRaw> {
    check(canReadPublicContacts())
    val ids = contacts.asSequence().filterNot { it.isPrivate() }.map { it.rawId.toLong() }
        .filter { it > 0 }.distinct().toList()
    val proof = HashMap<Long, PublicContactOwner.LiveRaw>(ids.size)
    ids.chunked(400).forEach { chunk ->
        val selection = "${RawContacts._ID} IN (${chunk.joinToString(",") { "?" }})"
        val requested = chunk.toHashSet()
        checkNotNull(contentResolver.query(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID, RawContacts.CONTACT_ID,
            RawContacts.ACCOUNT_NAME, RawContacts.ACCOUNT_TYPE, RawContacts.VERSION, RawContacts.DELETED, RawContacts.DATA_SET),
            selection, chunk.map(Long::toString).toTypedArray(), null)).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                check(id in requested && id !in proof)
                // A not-yet-aggregated raw contact is no valid identity for a detail action.
                val row = PublicContactOwner.LiveRaw(id, if (cursor.isNull(1)) 0 else cursor.getLong(1),
                    cursor.getString(2).orEmpty(), cursor.getString(3).orEmpty(),
                    if (cursor.isNull(4)) -1 else cursor.getLong(4), cursor.isNull(5) || cursor.getInt(5) != 0, cursor.getString(6))
                proof[id] = row
            }
        }
    }
    check(canReadPublicContacts())
    return proof
}

internal fun visiblePublicRows(rows: List<Contact>, proof: Map<Long, PublicContactOwner.LiveRaw>,
    ignored: Set<String>): List<Contact> {
    val candidates = rows.filterNot { it.isPrivate() }
        .map { PublicContactCandidate(it.publicContactOwner(), it.getNameToDisplay(), it) }
    // Phone's own local private namespace is not the Android raw provider and is not
    // validated or collapsed with public rows; the separately verified companion path remains unchanged.
    return (verifiedPublicCandidates(candidates, proof, ignored) + rows.filter { it.isPrivate() }).sorted()
}

/** Preserve the established public viewer/chooser order. Private routes never use this policy. */
internal fun preferredPublicContactsPackage(isInstalled: (String) -> Boolean): String? =
    listOf("com.shomer.contacts", "com.shomer.contacts.debug").firstOrNull(isInstalled)

private data class ExactPublicRoute(val rawUri: Uri, val fallbackLookup: Uri?,
    val accountKey: String, val companion: String?)

private fun Context.canReadPublicContacts() =
    checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

/** Resolve only the selected row, twice across its small data read. No broad contacts query,
 * name search, or lookup-key inference is needed to open a contact in Shomer Contacts. */
private fun Context.resolvePublicRoute(owner: PublicContactOwner, ignored: Set<String>,
    companion: String?, indexedProof: PublicContactOwner.LiveRaw?, allowFallback: Boolean = true): ExactPublicRoute? = runCatching {
    if (!canReadPublicContacts() || owner.rawId <= 0 || owner.aggregateId <= 0) return null
    val rawUri = ContentUris.withAppendedId(RawContacts.CONTENT_URI, owner.rawId)
    fun rawRevision(): PublicContactOwner.LiveRaw? =
        contentResolver.query(rawUri, arrayOf(RawContacts._ID, RawContacts.CONTACT_ID,
            RawContacts.ACCOUNT_NAME, RawContacts.ACCOUNT_TYPE, RawContacts.VERSION, RawContacts.DELETED, RawContacts.DATA_SET),
            null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0) || cursor.isNull(1) || cursor.isNull(4) || cursor.isNull(5)) return@use null
            val row = PublicContactOwner.LiveRaw(cursor.getLong(0), cursor.getLong(1),
                cursor.getString(2).orEmpty(), cursor.getString(3).orEmpty(), cursor.getLong(4), cursor.getInt(5) != 0, cursor.getString(6))
            row.takeUnless { cursor.moveToNext() }
        }
    val revision = rawRevision()?.takeIf { owner.accepts(it, ignored) &&
        (indexedProof == null || indexedProof == it) } ?: return null
    val nameType = CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE
    val organizationType = CommonDataKinds.Organization.CONTENT_ITEM_TYPE
    val phoneType = CommonDataKinds.Phone.CONTENT_ITEM_TYPE
    var anchor = false
    val phones = ArrayList<String>()
    checkNotNull(contentResolver.query(Data.CONTENT_URI, arrayOf(Data.RAW_CONTACT_ID,
        Data.CONTACT_ID, Data.MIMETYPE, Data.DATA1),
        "${Data.RAW_CONTACT_ID} = ? AND ${Data.MIMETYPE} IN (?, ?, ?)",
        arrayOf(owner.rawId.toString(), nameType, organizationType, phoneType), null)).use { cursor ->
        while (cursor.moveToNext()) {
            if (cursor.isNull(1) || cursor.getLong(0) != owner.rawId || cursor.getLong(1) != owner.aggregateId) return null
            when (cursor.getString(2)) {
                nameType, organizationType -> anchor = true
                phoneType -> cursor.getString(3)?.let(phones::add)
            }
        }
    }
    if (!owner.acceptsData(anchor, phones)) return null

    // Ordinary Android viewers expect the aggregate quick-contact URI. Keep that familiar
    // default only for an aggregate with exactly one live raw row; linked records cannot
    // be safely handed off to an arbitrary aggregate representative.
    fun soleMember(): Boolean {
        val members = ArrayList<Long>()
        checkNotNull(contentResolver.query(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID),
            "${RawContacts.CONTACT_ID} = ? AND ${RawContacts.DELETED} = 0",
            arrayOf(owner.aggregateId.toString()), null)).use { cursor ->
            while (cursor.moveToNext() && members.size < 2) members.add(cursor.getLong(0))
        }
        return owner.soleMember(members)
    }
    val fallback = if (allowFallback && companion == null && soleMember()) {
        val aggregateUri = ContentUris.withAppendedId(Contacts.CONTENT_URI, owner.aggregateId)
        val key = contentResolver.query(aggregateUri, arrayOf(Contacts._ID, Contacts.LOOKUP_KEY),
            null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst() || cursor.getLong(0) != owner.aggregateId) return@use null
            val lookup = cursor.getString(1)?.takeIf(String::isNotBlank)
            lookup.takeUnless { cursor.moveToNext() }
        }
        val lookup = key?.let { Contacts.getLookupUri(owner.aggregateId, it) }
        val resolves = lookup?.let {
            contentResolver.query(it, arrayOf(Contacts._ID), null, null, null)?.use { cursor ->
                cursor.moveToFirst() && cursor.getLong(0) == owner.aggregateId && !cursor.moveToNext()
            }
        } == true
        lookup.takeIf { resolves && soleMember() }
    } else null
    if (rawRevision() != revision || !canReadPublicContacts()) return null
    ExactPublicRoute(rawUri, fallback, revision.accountKey, companion)
}.getOrNull()

/** One selected SMS contact is a raw identity too; it does not need a viewer URI. */
internal fun Context.verifyPublicMessageOwner(owner: PublicContactOwner, ignored: Set<String>,
    indexedProof: PhoneContactsIndex.ActionRawProof): Boolean =
    (!indexedProof.retained || indexedProof.row != null) &&
        resolvePublicRoute(owner, ignored, null, indexedProof.row, allowFallback = false) != null

/** One outstanding public detail action per activity; never let a slow response take over
 * another keypad selection, a changed provider generation, or a permission-lost screen. */
private object PublicRouteRequests {
    private val active = WeakHashMap<Activity, Any>()
    fun begin(activity: Activity): Any = Any().also { active[activity] = it }
    fun owns(activity: Activity, token: Any): Boolean = active[activity] === token
    fun finish(activity: Activity, token: Any) {
        if (owns(activity, token)) active.remove(activity)
    }
}

internal fun Activity.openExactPublicContact(contact: Contact, edit: Boolean = false,
    stillCurrent: () -> Boolean = { true }) {
    // The private namespace must never reach even a raw-ID query.
    if (contact.isPrivate() || !stillCurrent()) return
    val expected = contact.publicContactOwner()
    val generation = PhoneContactsIndex.currentGeneration()
    val ignored = config.ignoredContactSources.toSet()
    val indexedProof = PhoneContactsIndex.currentPublicRawProof(this, expected)
    val token = PublicRouteRequests.begin(this)
    ensureBackgroundThread {
        val route = if (indexedProof.retained && indexedProof.row == null) null
        else resolvePublicRoute(expected, ignored, dumberKitContacts(), indexedProof.row)
        runOnUiThread {
            if (!PublicRouteRequests.owns(this, token)) return@runOnUiThread
            PublicRouteRequests.finish(this, token)
            if (isFinishing || isDestroyed || !stillCurrent() ||
                (this as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == false) return@runOnUiThread
            if (route == null || !canReadPublicContacts() ||
                route.accountKey in config.ignoredContactSources || ignored != config.ignoredContactSources.toSet() ||
                generation != PhoneContactsIndex.currentGeneration()) {
                PhoneContactsIndex.invalidateIfCurrent(generation)
                toast(R.string.phone_public_contact_changed)
                return@runOnUiThread
            }
            if (route.companion != dumberKitContacts()) {
                toast(R.string.phone_public_contact_changed)
                return@runOnUiThread
            }
            val intent = if (route.companion != null || route.fallbackLookup == null) {
                Intent(if (edit) Intent.ACTION_EDIT else Intent.ACTION_VIEW).apply {
                    setDataAndType(route.rawUri, RawContacts.CONTENT_ITEM_TYPE)
                    route.companion?.let { setPackage(it) }
                }
            } else if (edit) {
                Intent(Intent.ACTION_EDIT).setDataAndType(route.fallbackLookup, Contacts.CONTENT_ITEM_TYPE)
            } else {
                Intent(ContactsContract.QuickContact.ACTION_QUICK_CONTACT).setData(route.fallbackLookup)
            }
            startActivityOnTop(intent)
        }
    }
}
