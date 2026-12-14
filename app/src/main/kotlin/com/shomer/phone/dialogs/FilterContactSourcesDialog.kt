package com.shomer.phone.dialogs

import androidx.appcompat.app.AlertDialog
import org.fossify.commons.extensions.*
import org.fossify.commons.helpers.ContactsHelper
import org.fossify.commons.helpers.MyContactsContentProvider
import org.fossify.commons.helpers.SMT_PRIVATE
import org.fossify.commons.models.contacts.ContactSource
import com.shomer.phone.R
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.adapters.FilterContactSourcesAdapter
import com.shomer.phone.databinding.DialogFilterContactSourcesBinding
import com.shomer.phone.extensions.config

class FilterContactSourcesDialog(val activity: SimpleActivity, private val callback: () -> Unit) {
    private val binding by activity.viewBinding(DialogFilterContactSourcesBinding::inflate)

    private var dialog: AlertDialog? = null
    private var contactSources = ArrayList<ContactSource>()
    private var countsBySourceName: Map<String, Int>? = null
    private var isContactSourcesReady = false

    init {
        val contactHelper = ContactsHelper(activity)
        contactHelper.getContactSources { sources ->
            val snapshot = sources.map { it.copy() }
            activity.runOnUiThread {
                contactSources = ArrayList(snapshot)
                isContactSourcesReady = true
                processDataIfReady()
            }
        }

        contactHelper.getContacts(getAll = true, showOnlyContactsWithNumbers = true) { contacts ->
            val counts = contacts.groupingBy { it.source }.eachCount().toMutableMap()
            val privateCursor = activity.getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true)
            MyContactsContentProvider.getContacts(activity, privateCursor).forEach { contact ->
                counts[contact.source] = (counts[contact.source] ?: 0) + 1
            }
            activity.runOnUiThread {
                countsBySourceName = counts
                processDataIfReady()
            }
        }
    }

    private fun processDataIfReady() {
        if (!isContactSourcesReady || activity.isFinishing || activity.isDestroyed) return
        val counts = countsBySourceName
        val sourcesWithCount = contactSources.map { source ->
            source.copy(count = if (counts != null) counts[source.name] ?: 0 else -1)
        }
        val existing = dialog
        if (existing != null) {
            if (existing.isShowing) {
                (binding.filterContactSourcesList.adapter as? FilterContactSourcesAdapter)?.updateCounts(sourcesWithCount)
            }
            return
        }

        binding.filterContactSourcesList.adapter =
            FilterContactSourcesAdapter(activity, sourcesWithCount, activity.getVisibleContactSources())
        activity.getAlertDialogBuilder()
            .setPositiveButton(R.string.ok) { _, _ -> confirmContactSources() }
            .setNegativeButton(R.string.cancel, null)
            .apply {
                activity.setupDialogStuff(binding.root, this) { alertDialog ->
                    dialog = alertDialog
                }
            }
    }

    private fun confirmContactSources() {
        val selectedContactSources = (binding.filterContactSourcesList.adapter as FilterContactSourcesAdapter).getSelectedContactSources()
        val selectedIds = selectedContactSources.mapTo(HashSet()) { it.getFullIdentifier() }
        val ignoredContactSources = contactSources.filter { it.getFullIdentifier() !in selectedIds }.map {
            if (it.type == SMT_PRIVATE) SMT_PRIVATE else it.getFullIdentifier()
        }.toHashSet()

        if (activity.getVisibleContactSources() != ignoredContactSources) {
            activity.config.ignoredContactSources = ignoredContactSources
            callback()
        }
        dialog?.dismiss()
    }
}
