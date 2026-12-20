package com.shomer.phone.dialogs

import android.view.KeyEvent
import androidx.appcompat.app.AlertDialog
import org.fossify.commons.extensions.beGoneIf
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.getFormattedDuration
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.helpers.PERMISSION_READ_CALL_LOG
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.viewBinding
import com.shomer.phone.R
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.adapters.RecentCallsAdapter
import com.shomer.phone.databinding.DialogNumberHistoryBinding
import com.shomer.phone.extensions.config
import com.shomer.phone.helpers.NumberHistoryFocus
import com.shomer.phone.helpers.RecentsHelper
import com.shomer.phone.helpers.applyOwnedKeypadWindow
import com.shomer.phone.helpers.cancelDpadFocusRetry
import com.shomer.phone.helpers.focusItem
import com.shomer.phone.models.RecentCall

/** Every call kept for one number, how long they talked in all, and a note of the user's own. */
class NumberHistoryDialog(val activity: SimpleActivity, val number: String, val title: String) {
    private var dialog: AlertDialog? = null
    private val initialFocus = NumberHistoryFocus()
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
                    alertDialog.applyOwnedKeypadWindow(activity)
                    alertDialog.setOnKeyListener { _, _, key ->
                        if (key.action == KeyEvent.ACTION_DOWN) cancelInitialFocus()
                        false
                    }
                    alertDialog.setOnDismissListener { cancelInitialFocus() }
                    alertDialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                        cancelInitialFocus()
                        editNote()
                    }
                }
            }

        loadCallsForNumber(activity, number) { calls ->
            activity.runOnUiThread {
                val owner = dialog?.takeIf { it.isShowing } ?: return@runOnUiThread
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (!activity.hasPermission(PERMISSION_READ_CALL_LOG)) {
                    binding.numberHistorySummary.setText(R.string.phone_history_permission_missing)
                    return@runOnUiThread
                }
                if (calls == null) {
                    binding.numberHistorySummary.setText(R.string.port_redial_history_unavailable)
                } else {
                    showCalls(calls, owner)
                }
            }
        }
    }

    private fun cancelInitialFocus() {
        initialFocus.cancel()
        binding.numberHistoryList.cancelDpadFocusRetry()
    }

    private fun showCalls(calls: List<RecentCall>, owner: AlertDialog) {
        val talkSeconds = calls.sumOf { it.duration }
        binding.numberHistorySummary.text = activity.resources.getQuantityString(
            R.plurals.port_number_summary, calls.size, calls.size, talkSeconds.getFormattedDuration(true)
        )
        val list = binding.numberHistoryList
        RecentCallsAdapter(
            activity = activity,
            recyclerView = list,
            refreshItemsListener = null,
            showOverflowMenu = false,
            itemClick = {}
        ).apply {
            list.adapter = this
            updateItems(calls) {
                if (dialog !== owner || !owner.isShowing || activity.isFinishing || activity.isDestroyed) return@updateItems
                if (initialFocus.take(calls.isNotEmpty())) {
                    list.requestFocusFromTouch()
                    list.focusItem(0, waitForLayout = true)
                }
            }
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
        fun loadCallsForNumber(activity: SimpleActivity, number: String, limit: Int = 1_000,
            callback: (List<RecentCall>?) -> Unit) {
            if (!activity.hasPermission(PERMISSION_READ_CALL_LOG)) { callback(null); return }
            val helper = RecentsHelper(activity)
            var unavailable = false
            helper.getRecentCalls(queryLimit = RecentsHelper.MAX_HISTORY_READ, onUnavailable = { unavailable = true }) { calls ->
                ensureBackgroundThread {
                    callback(if (unavailable) null else runCatching {
                        helper.mergedHistory(calls, number, limit = limit)
                    }.getOrNull())
                }
            }
        }
    }
}
