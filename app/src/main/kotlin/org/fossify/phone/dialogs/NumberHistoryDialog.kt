package org.fossify.phone.dialogs

import android.telephony.PhoneNumberUtils
import android.view.View
import androidx.appcompat.app.AlertDialog
import org.fossify.commons.extensions.beGoneIf
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.getFormattedDuration
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.viewBinding
import org.fossify.phone.R
import org.fossify.phone.activities.SimpleActivity
import org.fossify.phone.adapters.RecentCallsAdapter
import org.fossify.phone.databinding.DialogNumberHistoryBinding
import org.fossify.phone.extensions.config
import org.fossify.phone.helpers.CallArchive
import org.fossify.phone.helpers.RecentsHelper
import org.fossify.phone.models.RecentCall

/** Every call kept for one number, how long they talked in all, and a note of the user's own. */
class NumberHistoryDialog(val activity: SimpleActivity, val number: String, val title: String) {
    private var dialog: AlertDialog? = null
    private val binding by activity.viewBinding(DialogNumberHistoryBinding::inflate)

    init {
        binding.numberHistorySummary.text = activity.getString(R.string.port_loading_calls)
        showNote()
        activity.getAlertDialogBuilder()
            .setPositiveButton(org.fossify.commons.R.string.ok, null)
            .setNeutralButton(R.string.port_note, null)
            .apply {
                activity.setupDialogStuff(binding.root, this, 0, title) { alertDialog ->
                    dialog = alertDialog
                    alertDialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { editNote() }
                }
            }

        loadCallsForNumber(activity, number) { calls ->
            activity.runOnUiThread { showCalls(calls) }
        }
    }

    private fun showCalls(calls: List<RecentCall>) {
        val talkSeconds = calls.sumOf { it.duration }
        binding.numberHistorySummary.text = activity.resources.getQuantityString(
            R.plurals.port_number_summary, calls.size, calls.size, talkSeconds.getFormattedDuration(true)
        )
        RecentCallsAdapter(
            activity = activity,
            recyclerView = binding.numberHistoryList,
            refreshItemsListener = null,
            showOverflowMenu = false,
            itemClick = {}
        ).apply {
            binding.numberHistoryList.adapter = this
            updateItems(calls)
        }
    }

    private fun showNote() {
        val note = activity.config.getNumberNote(number)
        binding.numberHistoryNote.text = note
        binding.numberHistoryNote.beGoneIf(note.isEmpty())
    }

    private fun editNote() {
        DpadTextInputDialog(activity, R.string.port_note, activity.config.getNumberNote(number), allowEmpty = true) {
            activity.config.setNumberNote(number, it)
            showNote()
        }
    }

    companion object {
        // the call log holds a few thousand rows at most, so look them all through; older calls come from the archive
        private const val ALL_CALLS_LIMIT = 10000

        fun loadCallsForNumber(activity: SimpleActivity, number: String, callback: (List<RecentCall>) -> Unit) {
            RecentsHelper(activity).getRecentCalls(queryLimit = ALL_CALLS_LIMIT) { calls ->
                callback(CallArchive.get(activity).mergeWith(calls.filter { PhoneNumberUtils.compare(it.phoneNumber, number) }, number))
            }
        }
    }
}
