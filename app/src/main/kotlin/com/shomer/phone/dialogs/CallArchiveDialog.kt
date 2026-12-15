package com.shomer.phone.dialogs

import android.view.KeyEvent
import androidx.appcompat.app.AlertDialog
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.PERMISSION_READ_CALL_LOG
import org.fossify.commons.helpers.ensureBackgroundThread
import com.shomer.phone.R
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.adapters.RecentCallsAdapter
import com.shomer.phone.databinding.DialogNumberHistoryBinding
import com.shomer.phone.helpers.RecentsHelper
import com.shomer.phone.helpers.ArchivePageAction
import com.shomer.phone.helpers.ArchivePageFocus
import com.shomer.phone.helpers.applyOwnedKeypadWindow
import com.shomer.phone.helpers.cancelDpadFocusRetry
import com.shomer.phone.helpers.focusItem
import com.shomer.phone.models.RecentCall
import com.shomer.phone.models.HistoryIdentity

/** The app-retained archive: one bounded page in the dialog at a time. */
class CallArchiveDialog(val activity: SimpleActivity) {
    private val binding by activity.viewBinding(DialogNumberHistoryBinding::inflate)
    private var dialog: AlertDialog? = null
    private val helper = RecentsHelper(activity)
    private var pageAction: ArchivePageAction? = null
    private val pageFocus = ArchivePageFocus()
    private var busy = false
    private companion object { const val PAGE = 200 }

    init {
        binding.numberHistorySummary.text = activity.getString(R.string.port_loading_calls)
        binding.numberHistoryNote.beGone()
        activity.getAlertDialogBuilder()
            .setPositiveButton(org.fossify.commons.R.string.ok, null)
            .setNeutralButton(R.string.phone_history_load_more, null)
            .apply {
                activity.setupDialogStuff(binding.root, this, R.string.port_call_archive) { created ->
                    dialog = created
                    created.applyOwnedKeypadWindow(activity)
                    created.setOnKeyListener { _, _, key ->
                        if (key.action == KeyEvent.ACTION_DOWN) cancelPageFocus()
                        false
                    }
                    created.setOnDismissListener { cancelPageFocus() }
                    created.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                        pageAction?.let { load(it.offset) }
                    }
                    load(0)
                }
            }
    }

    private fun cancelPageFocus() {
        pageFocus.cancel()
        binding.numberHistoryList.cancelDpadFocusRetry()
    }

    private fun load(target: Int) {
        val owner = dialog?.takeIf { it.isShowing } ?: return
        if (busy) return
        cancelPageFocus()
        if (!activity.hasPermission(PERMISSION_READ_CALL_LOG)) {
            binding.numberHistorySummary.setText(R.string.phone_history_permission_missing)
            binding.numberHistoryList.adapter = null
            binding.numberHistoryNote.beGone()
            showPageAction(null)
            owner.getButton(AlertDialog.BUTTON_POSITIVE).requestFocusFromTouch()
            return
        }
        busy = true
        val request = pageFocus.begin()
        showPageAction(null)
        var unavailable = false
        helper.getRecentCalls(queryLimit = RecentsHelper.QUERY_LIMIT, onUnavailable = { unavailable = true }) { live ->
            ensureBackgroundThread {
                val result = if (unavailable) null
                    else runCatching { helper.mergedHistory(live, limit = PAGE + 1, offset = target) }.getOrNull()
                activity.runOnUiThread {
                    if (dialog !== owner || !owner.isShowing || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    busy = false
                    showCalls(result, target, owner, request)
                }
            }
        }
    }

    private fun showPageAction(action: ArchivePageAction?) {
        pageAction = action
        dialog?.getButton(AlertDialog.BUTTON_NEUTRAL)?.apply {
            isEnabled = action != null
            setText(if (action is ArchivePageAction.Retry) R.string.phone_history_retry
                else R.string.phone_history_load_more)
        }
    }

    private fun showCalls(calls: List<RecentCall>?, target: Int, owner: AlertDialog, request: Long) {
        val readable = activity.hasPermission(PERMISSION_READ_CALL_LOG)
        val rows = if (readable) calls?.take(PAGE).orEmpty() else emptyList()
        binding.numberHistorySummary.text = when {
            !readable -> activity.getString(R.string.phone_history_permission_missing)
            calls == null -> activity.getString(R.string.phone_history_view_failed)
            rows.isEmpty() -> activity.getString(R.string.port_call_archive_empty)
            else -> activity.getString(R.string.phone_history_page, target + 1, target + rows.size)
        }
        binding.numberHistoryNote.apply {
            setText(R.string.phone_history_old_calls_redacted)
            beVisibleIf(rows.any { (it.historyIdentity as? HistoryIdentity.Archived)?.presentation == 0 })
        }
        val action = ArchivePageAction.afterLoad(target, calls?.size, readable, PAGE)
        showPageAction(action)
        val list = binding.numberHistoryList
        RecentCallsAdapter(activity, recyclerView = list, refreshItemsListener = null,
            showOverflowMenu = false, itemClick = {}).apply {
            list.adapter = this
            updateItems(rows) {
                if (dialog !== owner || !owner.isShowing || activity.isFinishing || activity.isDestroyed) return@updateItems
                when (pageFocus.take(request, rows.isNotEmpty(), action is ArchivePageAction.Retry)) {
                    ArchivePageFocus.Destination.FIRST_ROW -> {
                        list.requestFocusFromTouch()
                        list.focusItem(0, waitForLayout = true)
                    }
                    ArchivePageFocus.Destination.RETRY ->
                        owner.getButton(AlertDialog.BUTTON_NEUTRAL).requestFocusFromTouch()
                    ArchivePageFocus.Destination.CLOSE ->
                        owner.getButton(AlertDialog.BUTTON_POSITIVE).requestFocusFromTouch()
                    null -> Unit
                }
            }
        }
    }
}
