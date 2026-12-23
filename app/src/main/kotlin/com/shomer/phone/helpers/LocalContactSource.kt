package com.shomer.phone.helpers

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract.Groups
import android.provider.ContactsContract.RawContacts
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.getAllContactSources
import org.fossify.commons.helpers.ContactsHelper
import org.fossify.commons.helpers.SMT_PRIVATE
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.contacts.Contact
import org.fossify.commons.models.contacts.ContactSource
import org.fossify.commons.models.contacts.Group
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
internal fun Context.getVisibleContacts(onlyWithNumbers: Boolean, callback: (ArrayList<Contact>) -> Unit) {
    val app = applicationContext
    ensureBackgroundThread {
        val config = app.baseConfig
        val ignored = HashSet(config.ignoredContactSources)
        val visible = runCatching { app.visibleContactSourcesWithLocal().toHashSet() }.getOrDefault(HashSet())
        ContactsHelper(app).getContacts(getAll = true, ignoredContactSources = ignored, showOnlyContactsWithNumbers = false) { all ->
            ensureBackgroundThread {
                val rows = runCatching {
                    LocalContactSource.shown(all, visible, onlyWithNumbers, config.mergeDuplicateContacts)
                }.getOrDefault(ArrayList())
                Handler(Looper.getMainLooper()).post { callback(rows) }
            }
        }
    }
}
