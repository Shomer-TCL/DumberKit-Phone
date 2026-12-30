package com.shomer.phone.helpers

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract.CommonDataKinds
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.Groups
import android.provider.ContactsContract.RawContacts
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.extensions.getAllContactSources
import org.fossify.commons.extensions.normalizePhoneNumber
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.helpers.ContactsHelper
import org.fossify.commons.helpers.LocalContactsHelper
import org.fossify.commons.helpers.SMT_PRIVATE
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.PhoneNumber
import org.fossify.commons.models.contacts.Address
import org.fossify.commons.models.contacts.Contact
import org.fossify.commons.models.contacts.ContactSource
import org.fossify.commons.models.contacts.Email
import org.fossify.commons.models.contacts.Event
import org.fossify.commons.models.contacts.Group
import org.fossify.commons.models.contacts.IM
import org.fossify.commons.models.contacts.Organization
import java.util.Locale

/**
 * The OS local phonebook (raw contacts with no account) as a contact source.
 *
 * Fossify Commons lists it ("Phone storage", name "" and type "") only when no account
 * named "Phone" exists. The MediaTek contacts provider on the TCL Flip 2 always keeps a
 * settings row ("Phone", "Local Phone Account"), so Commons leaves the source out and its
 * visible-source filter drops every account-less contact: vCard imports and new contacts.
 */
internal object LocalContactSource {
    /** [ContactSource.getFullIdentifier] and the ignore key of the account-less source. */
    const val IDENTIFIER = ":"

    fun isLocal(source: ContactSource) = source.name.isEmpty() && source.type.isEmpty()

    /** [sources] plus the account-less source when the provider holds rows for it and Commons left it out. */
    fun withLocal(sources: List<ContactSource>, hasLocalRows: Boolean, label: String): ArrayList<ContactSource> {
        val result = ArrayList(sources)
        if (!hasLocalRows || result.any(::isLocal)) return result
        val privateAt = result.indexOfFirst { it.type == SMT_PRIVATE }
        result.add(if (privateAt < 0) result.size else privateAt, ContactSource("", "", label))
        return result
    }

    fun visibleNames(sources: List<ContactSource>, ignored: Set<String>): ArrayList<String> =
        sources.filter { it.getFullIdentifier() !in ignored }.mapTo(ArrayList()) { it.name }

    /** The rows shown in lists: the rules Commons' getContacts() applies, with the account-less source counted as visible. */
    fun shown(
        all: List<Contact>,
        visibleSources: Set<String>,
        onlyWithNumbers: Boolean,
        mergeDuplicates: Boolean,
    ): ArrayList<Contact> {
        val visible = all.filter { it.source in visibleSources && (!onlyWithNumbers || it.phoneNumbers.isNotEmpty()) }
        if (!mergeDuplicates) return ArrayList(visible).apply { sort() }
        val groupsByAggregate = HashMap<Int, ArrayList<Group>>()
        visible.forEach { if (it.groups.isNotEmpty()) groupsByAggregate.putIfAbsent(it.contactId, it.groups) }
        val merged = visible.groupBy { it.getNameToDisplay().lowercase(Locale.getDefault()) }.values.mapTo(ArrayList()) { same ->
            if (same.size == 1) same.first() else same.sortedByDescending { it.getStringToCompare().length }.first()
        }
        merged.forEach { contact ->
            if (contact.groups.isEmpty()) groupsByAggregate[contact.contactId]?.let { contact.groups = it }
        }
        merged.sort()
        return merged
    }

    fun hasLocalRows(context: Context): Boolean = try {
        val where = "${RawContacts.ACCOUNT_NAME} IS NULL AND ${RawContacts.ACCOUNT_TYPE} IS NULL AND ${RawContacts.DELETED} = 0"
        listOf(RawContacts.CONTENT_URI to RawContacts._ID, Groups.CONTENT_URI to Groups._ID).any { (uri, id) ->
            context.contentResolver.query(uri, arrayOf(id), where, null, null)?.use { it.moveToFirst() } == true
        }
    } catch (_: Exception) {
        false
    }

    /** The kinds of row Commons loads per listed source, and so leaves out for account-less contacts. */
    private val DETAIL_TYPES = arrayOf(
        CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
        CommonDataKinds.Email.CONTENT_ITEM_TYPE,
        CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE,
        CommonDataKinds.Im.CONTENT_ITEM_TYPE,
        CommonDataKinds.Event.CONTENT_ITEM_TYPE,
        CommonDataKinds.Note.CONTENT_ITEM_TYPE,
        CommonDataKinds.Nickname.CONTENT_ITEM_TYPE,
        CommonDataKinds.Organization.CONTENT_ITEM_TYPE,
        CommonDataKinds.Website.CONTENT_ITEM_TYPE,
        CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE,
    )

    /** One provider data row; [data] holds DATA1 to DATA10. */
    class DetailRow(val rawId: Int, val mimetype: String, val isPrimary: Boolean, private val data: List<String?>) {
        fun text(column: Int): String? = data.getOrNull(column - 1)
        fun number(column: Int): Int = text(column)?.toIntOrNull() ?: 0
    }

    /** Fills [contacts] from their own rows, reading each field as Commons' ContactsHelper does. */
    fun fillDetails(contacts: List<Contact>, rows: List<DetailRow>, groupTitles: Map<Long, String>, normalize: (String) -> String) {
        val rowsByContact = rows.groupBy { it.rawId }
        for (contact in contacts) {
            val numbers = ArrayList<PhoneNumber>()
            val emails = ArrayList<Email>()
            val addresses = ArrayList<Address>()
            val ims = ArrayList<IM>()
            val events = ArrayList<Event>()
            val websites = ArrayList<String>()
            val groups = ArrayList<Group>()
            var notes = ""
            var nickname = ""
            var organization = Organization("", "")
            for (row in rowsByContact[contact.id].orEmpty()) {
                if (row.mimetype == CommonDataKinds.Organization.CONTENT_ITEM_TYPE) {
                    val read = Organization(row.text(1).orEmpty(), row.text(4).orEmpty())
                    if (read.isNotEmpty()) organization = read
                    continue
                }
                val value = row.text(1) ?: continue
                when (row.mimetype) {
                    CommonDataKinds.Phone.CONTENT_ITEM_TYPE ->
                        numbers += PhoneNumber(value, row.number(2), row.text(3).orEmpty(), row.text(4) ?: normalize(value), row.isPrimary)
                    CommonDataKinds.Email.CONTENT_ITEM_TYPE -> emails += Email(value, row.number(2), row.text(3).orEmpty())
                    CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE -> addresses += Address(
                        value, row.number(2), row.text(3).orEmpty(),
                        country = row.text(10).orEmpty(), region = row.text(8).orEmpty(), city = row.text(7).orEmpty(),
                        postcode = row.text(9).orEmpty(), pobox = row.text(5).orEmpty(), street = row.text(4).orEmpty(),
                        neighborhood = row.text(6).orEmpty(),
                    )
                    CommonDataKinds.Im.CONTENT_ITEM_TYPE -> ims += IM(value, row.number(5), row.text(6).orEmpty())
                    CommonDataKinds.Event.CONTENT_ITEM_TYPE -> events += Event(value, row.number(2))
                    CommonDataKinds.Note.CONTENT_ITEM_TYPE -> notes = value
                    CommonDataKinds.Nickname.CONTENT_ITEM_TYPE -> nickname = value
                    CommonDataKinds.Website.CONTENT_ITEM_TYPE -> websites += value
                    CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE -> {
                        val id = value.toLongOrNull()
                        groupTitles[id]?.let { groups += Group(id, it) }
                    }
                }
            }
            contact.phoneNumbers = numbers
            contact.emails = emails
            contact.addresses = addresses
            contact.IMs = ims
            contact.events = events
            contact.websites = websites
            contact.notes = notes
            contact.nickname = nickname
            contact.organization = organization
            if (groups.isNotEmpty()) contact.groups = groups
        }
    }

    /**
     * The dial/search index uses one bulk device Data read instead of Commons'
     * separate per-field/provider/account queries followed by a second local-phonebook read.
     * Structured names take precedence over organization anchors, and all existing
     * searchable detail kinds are retained. This is not a lean phone-only replacement for
     * a real contact: the normal Contacts menu/search still sees every prior field.
     * Unsupported strict projections or an oversized provider fall back to the old path.
     */
    fun readIndexedContacts(context: Context, visibleSources: Set<String>, ignored: Set<String>): ArrayList<Contact> {
        val names = HashMap<Int, Contact>()
        val details = ArrayList<DetailRow>()
        val structured = CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE
        val organization = CommonDataKinds.Organization.CONTENT_ITEM_TYPE
        val kinds = arrayOf(structured) + DETAIL_TYPES
        val data = arrayOf(Data.DATA1, Data.DATA2, Data.DATA3, Data.DATA4, Data.DATA5,
            Data.DATA6, Data.DATA7, Data.DATA8, Data.DATA9, Data.DATA10)
        val columns = arrayOf(Data.RAW_CONTACT_ID, Data.CONTACT_ID, Data.MIMETYPE, Data.IS_PRIMARY,
            RawContacts.ACCOUNT_NAME, RawContacts.ACCOUNT_TYPE,
            CommonDataKinds.StructuredName.PHOTO_URI, CommonDataKinds.StructuredName.PHOTO_THUMBNAIL_URI,
            CommonDataKinds.StructuredName.STARRED, CommonDataKinds.StructuredName.CUSTOM_RINGTONE) + data
        checkNotNull(context.contentResolver.query(Data.CONTENT_URI, columns,
            "${Data.MIMETYPE} IN (${kinds.joinToString(",") { "?" }})", kinds, Data._ID)).use { cursor ->
            var count = 0
            while (cursor.moveToNext()) {
                check(++count <= 80_000) { "Contact index projection exceeds bounded reader" }
                val source = cursor.getString(4).orEmpty()
                val accountType = cursor.getString(5).orEmpty()
                if (source !in visibleSources || "$source:$accountType" in ignored) continue
                val id = cursor.getInt(0)
                val aggregate = cursor.getInt(1)
                val mime = checkNotNull(cursor.getString(2))
                if (id <= 0 || aggregate <= 0) continue
                if (mime == structured || mime == organization) {
                    val old = names[id]
                    if (old == null || mime == structured || old.mimetype != structured) {
                        val named = mime == structured
                        names[id] = Contact(id = id, contactId = aggregate, source = source, mimetype = mime,
                            prefix = if (named) cursor.getString(13).orEmpty() else "",
                            firstName = if (named) cursor.getString(11).orEmpty() else "",
                            middleName = if (named) cursor.getString(14).orEmpty() else "",
                            surname = if (named) cursor.getString(12).orEmpty() else "",
                            suffix = if (named) cursor.getString(15).orEmpty() else "",
                            photoUri = cursor.getString(6).orEmpty(), thumbnailUri = cursor.getString(7).orEmpty(),
                            starred = cursor.getInt(8), ringtone = cursor.getString(9))
                    }
                }
                if (mime != structured) details += DetailRow(id, mime, cursor.getInt(3) != 0,
                    data.indices.map { col -> cursor.getString(col + 10).also { check(it == null || it.length <= 65_536) } })
            }
        }
        val groups = HashMap<Long, String>()
        ContactsHelper(context).getStoredGroupsSync().forEach { it.id?.let { id -> groups[id] = it.title } }
        val candidates = names.values.toList()
        fillDetails(candidates, details, groups) { it.normalizePhoneNumber() }
        // Preserve aggregate group visibility used for duplicate merged display candidates.
        val aggregateGroups = candidates.filter { it.groups.isNotEmpty() }.groupBy { it.contactId }
            .mapValues { (_, rows) -> ArrayList(rows.flatMap { it.groups }.distinctBy { it.id }) }
        candidates.forEach { if (it.groups.isEmpty()) aggregateGroups[it.contactId]?.let { groupsForContact ->
            it.groups = ArrayList(groupsForContact)
        } }
        check(context.hasPermission(org.fossify.commons.helpers.PERMISSION_READ_CONTACTS))
        val localPrivate = if (SMT_PRIVATE in visibleSources) LocalContactsHelper(context).getAllContacts() else emptyList()
        PhonePerf.record("index_bulk_contacts")
        return shown(candidates + localPrivate, visibleSources, true, false)
    }

    fun readDetails(context: Context): List<DetailRow> {
        val data = arrayOf(Data.DATA1, Data.DATA2, Data.DATA3, Data.DATA4, Data.DATA5, Data.DATA6, Data.DATA7, Data.DATA8, Data.DATA9, Data.DATA10)
        val rows = ArrayList<DetailRow>()
        checkNotNull(context.contentResolver.query(
            Data.CONTENT_URI,
            arrayOf(Data.RAW_CONTACT_ID, Data.MIMETYPE, Data.IS_PRIMARY) + data,
            "${RawContacts.ACCOUNT_NAME} IS NULL AND ${Data.MIMETYPE} IN (${DETAIL_TYPES.joinToString(",") { "?" }})",
            DETAIL_TYPES,
            Data._ID,
        )).use { cursor ->
            while (cursor.moveToNext()) {
                rows += DetailRow(cursor.getInt(0), cursor.getString(1), cursor.getInt(2) != 0, data.indices.map { cursor.getString(it + 3) })
            }
        }
        return rows
    }
}

/**
 * ContactsHelper.getContacts(getAll = true) with complete account-less contacts. Commons returns
 * their names, but loads numbers, emails and every other detail only for the sources it lists, so
 * on MediaTek they came back empty. The callback runs on the main thread, as Commons' does.
 */
internal fun Context.getAllContactsWithLocal(ignored: HashSet<String> = hashSetOf(), callback: (ArrayList<Contact>) -> Unit) {
    val app = applicationContext
    ContactsHelper(app).getContacts(getAll = true, ignoredContactSources = ignored, showOnlyContactsWithNumbers = false) { all ->
        ensureBackgroundThread {
            val local = all.filter { it.source.isEmpty() }
            if (local.isNotEmpty()) {
                try {
                    val titles = HashMap<Long, String>()
                    ContactsHelper(app).getStoredGroupsSync().forEach { group -> group.id?.let { titles[it] = group.title } }
                    LocalContactSource.fillDetails(local, LocalContactSource.readDetails(app), titles) { it.normalizePhoneNumber() }
                    all.sort()
                } catch (error: Exception) {
                    app.showErrorToast(error)
                }
            }
            Handler(Looper.getMainLooper()).post { callback(all) }
        }
    }
}

/** Every source, as Commons' getAllContactSources, plus the account-less phonebook. Call off the main thread. */
internal fun Context.contactSourcesWithLocal(): ArrayList<ContactSource> =
    LocalContactSource.withLocal(
        getAllContactSources(), LocalContactSource.hasLocalRows(this), getString(org.fossify.commons.R.string.phone_storage)
    )

/** Commons' getVisibleContactSources, plus the account-less phonebook unless the user hid it. Call off the main thread. */
internal fun Context.visibleContactSourcesWithLocal(): ArrayList<String> =
    LocalContactSource.visibleNames(contactSourcesWithLocal(), baseConfig.ignoredContactSources)

internal fun Context.getContactSourcesWithLocal(callback: (ArrayList<ContactSource>) -> Unit) {
    ensureBackgroundThread { callback(contactSourcesWithLocal()) }
}

/**
 * ContactsHelper.getContacts(showOnlyContactsWithNumbers = ...) without Commons' visible-source
 * filter, which drops account-less contacts on MediaTek. Loads every not-hidden source, then
 * filters and merges the same way with [LocalContactSource.shown]. The callback runs on the
 * main thread, as Commons' does.
 */
internal fun Context.getVisibleContacts(
    onlyWithNumbers: Boolean,
    mergeDuplicates: Boolean = baseConfig.mergeDuplicateContacts,
    callback: (ArrayList<Contact>) -> Unit,
) {
    val app = applicationContext
    ensureBackgroundThread {
        val config = app.baseConfig
        val ignored = HashSet(config.ignoredContactSources)
        val visible = runCatching { app.visibleContactSourcesWithLocal().toHashSet() }.getOrDefault(HashSet())
        app.getAllContactsWithLocal(ignored) { all ->
            ensureBackgroundThread {
                val rows = runCatching {
                    LocalContactSource.shown(all, visible, onlyWithNumbers, mergeDuplicates)
                }.getOrDefault(ArrayList())
                Handler(Looper.getMainLooper()).post { callback(rows) }
            }
        }
    }
}

/** Index-only admission; retain old provider compatibility for OEMs that reject a strict bulk projection. */
internal fun Context.getIndexedContacts(callback: (ArrayList<Contact>) -> Unit) {
    val app = applicationContext
    ensureBackgroundThread {
        val config = app.baseConfig
        val ignored = config.ignoredContactSources.toSet()
        Contact.sorting = config.sorting
        Contact.startWithSurname = config.startNameWithSurname
        val result = runCatching {
            val visible = app.visibleContactSourcesWithLocal().toSet()
            LocalContactSource.readIndexedContacts(app, visible, ignored)
        }
        if (result.isSuccess) Handler(Looper.getMainLooper()).post { callback(result.getOrThrow()) }
        else {
            PhonePerf.record("index_bulk_fallback")
            app.getVisibleContacts(onlyWithNumbers = true, mergeDuplicates = false, callback = callback)
        }
    }
}
