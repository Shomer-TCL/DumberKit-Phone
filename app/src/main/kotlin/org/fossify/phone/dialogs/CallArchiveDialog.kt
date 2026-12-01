package org.fossify.phone.dialogs

import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.phone.R
import org.fossify.phone.activities.SimpleActivity
import org.fossify.phone.adapters.RecentCallsAdapter
import org.fossify.phone.databinding.DialogNumberHistoryBinding
import org.fossify.phone.helpers.CallArchive
import org.fossify.phone.helpers.RecentsHelper
import org.fossify.phone.models.RecentCall

/** Every call the app has kept, also the ones the phone's own log has already dropped; newest first. */
class CallArchiveDialog(val activity: SimpleActivity) {
    private val binding by activity.viewBinding(DialogNumberHistoryBinding::inflate)

    companion object {
        // a list in a dialog stays light; older calls of one number show on that number's own page
        private const val SHOWN_LIMIT = 1000
    }

    init {
        binding.numberHistorySummary.text = activity.getString(R.string.port_loading_calls)
        binding.numberHistoryNote.beGone()
        activity.getAlertDialogBuilder()
            .setPositiveButton(org.fossify.commons.R.string.ok, null)
            .apply { activity.setupDialogStuff(binding.root, this, R.string.port_call_archive) }

        // a fresh look at the phone's log first, so the newest calls are in
        RecentsHelper(activity).getRecentCalls(queryLimit = 10000) { logCalls ->
            ensureBackgroundThread {
                val calls = try {
                    CallArchive.get(activity).mergeWith(logCalls)
                } catch (e: Exception) {
                    logCalls
                }
                activity.runOnUiThread { showCalls(calls) }
            }
        }
    }

    private fun showCalls(calls: List<RecentCall>) {
        if (activity.isFinishing || activity.isDestroyed) {
            return
        }

        binding.numberHistorySummary.text = if (calls.isEmpty()) {
            activity.getString(R.string.port_call_archive_empty)
        } else {
            activity.resources.getQuantityString(R.plurals.port_call_archive_summary, calls.size, calls.size)
        }

        RecentCallsAdapter(
            activity = activity,
            recyclerView = binding.numberHistoryList,
            refreshItemsListener = null,
            showOverflowMenu = false,
            itemClick = {}
        ).apply {
            binding.numberHistoryList.adapter = this
            updateItems(calls.take(SHOWN_LIMIT))
        }
    }
}
