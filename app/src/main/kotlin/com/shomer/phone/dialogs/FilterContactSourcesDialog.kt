package com.shomer.phone.dialogs

import androidx.appcompat.app.AlertDialog
import org.fossify.commons.extensions.*
import org.fossify.commons.helpers.ContactsHelper
import org.fossify.commons.helpers.MyContactsContentProvider
import org.fossify.commons.helpers.PERMISSION_READ_CONTACTS
import org.fossify.commons.models.contacts.ContactSource
import com.shomer.phone.R
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.adapters.FilterContactSourcesAdapter
import com.shomer.phone.databinding.DialogFilterContactSourcesBinding
import com.shomer.phone.extensions.config
import com.shomer.phone.helpers.ContactSourceSelection
import com.shomer.phone.helpers.applyOwnedKeypadWindow
import com.shomer.phone.helpers.cancelDpadFocusRetry
import com.shomer.phone.helpers.focusItem
import com.shomer.phone.helpers.getContactSourcesWithLocal

class FilterContactSourcesDialog(val activity: SimpleActivity, private val callback: () -> Unit) {
    private val binding by activity.viewBinding(DialogFilterContactSourcesBinding::inflate)

    private var dialog: AlertDialog? = null
    private var contactSources = ArrayList<ContactSource>()
    private var countsBySourceName: Map<String, Int>? = null
    private var isContactSourcesReady = false
    private var selection: ContactSourceSelection? = null

    init {
        if (activity.hasPermission(PERMISSION_READ_CONTACTS)) loadSources()
        else activity.toast(org.fossify.commons.R.string.no_contacts_permission)
    }

    private fun loadSources() {
        val contactHelper = ContactsHelper(activity)
        activity.getContactSourcesWithLocal { sources ->
            val snapshot = sources.map { it.copy() }
            activity.runOnUiThread {
                contactSources = ArrayList(snapshot)
                isContactSourcesReady = true
                processDataIfReady()
            }
        }

        contactHelper.getContacts(getAll = true, showOnlyContactsWithNumbers = true) { contacts ->
            if (!activity.hasPermission(PERMISSION_READ_CONTACTS)) return@getContacts
            val counts = runCatching {
                contacts.groupingBy { it.source }.eachCount().toMutableMap().apply {
                    activity.getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true).use { cursor ->
                        MyContactsContentProvider.getContacts(activity, cursor)
                    }.forEach { contact ->
                        this[contact.source] = (this[contact.source] ?: 0) + 1
                    }
                }
            }.getOrNull()
            activity.runOnUiThread {
                countsBySourceName = counts
                processDataIfReady()
            }
        }
    }

    private fun processDataIfReady() {
        if (!isContactSourcesReady || activity.isFinishing || activity.isDestroyed ||
            !activity.hasPermission(PERMISSION_READ_CONTACTS)) return
        val counts = countsBySourceName
        val idsByName = contactSources.groupBy { it.name }
        val sourcesWithCount = contactSources.map { source ->
            val unique = idsByName[source.name]?.map(ContactSource::getFullIdentifier)?.distinct()?.size == 1
            // Commons supplies only the account name per contact, so a combined count could mislabel two sources.
            source.copy(count = if (counts != null && unique) counts[source.name] ?: 0 else -1)
        }
        val existing = dialog
        if (existing != null) {
            if (existing.isShowing) {
                (binding.filterContactSourcesList.adapter as? FilterContactSourcesAdapter)?.updateCounts(sourcesWithCount)
            }
            return
        }

        val filter = ContactSourceSelection(contactSources.map(ContactSource::getFullIdentifier),
            activity.config.ignoredContactSources)
        selection = filter
        val list = binding.filterContactSourcesList
        list.adapter = FilterContactSourcesAdapter(activity, sourcesWithCount, filter)
        activity.getAlertDialogBuilder()
            .setPositiveButton(R.string.ok) { _, _ -> confirmContactSources() }
            .setNegativeButton(R.string.cancel, null)
            .apply {
                activity.setupDialogStuff(binding.root, this) { alertDialog ->
                    dialog = alertDialog
                    alertDialog.applyOwnedKeypadWindow(activity)
                    alertDialog.setOnDismissListener { list.cancelDpadFocusRetry() }
                    if (sourcesWithCount.isNotEmpty()) {
                        list.requestFocusFromTouch()
                        list.focusItem(0, waitForLayout = true)
                    }
                }
            }
    }

    private fun confirmContactSources() {
        if (activity.isFinishing || activity.isDestroyed || dialog?.isShowing != true) return
        if (!activity.hasPermission(PERMISSION_READ_CONTACTS)) {
            activity.toast(org.fossify.commons.R.string.no_contacts_permission)
            return
        }
        val previous = activity.config.ignoredContactSources
        val updated = selection?.applyTo(previous) ?: return
        if (updated != previous) {
            activity.config.ignoredContactSources = updated
            callback()
        }
    }
}
