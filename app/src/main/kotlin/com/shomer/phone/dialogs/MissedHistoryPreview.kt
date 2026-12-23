package com.shomer.phone.dialogs

import androidx.appcompat.app.AlertDialog
import com.shomer.phone.R
import com.shomer.phone.activities.MissedCallActionActivity
import com.shomer.phone.adapters.RecentCallsAdapter
import com.shomer.phone.databinding.DialogNumberHistoryBinding
import com.shomer.phone.helpers.RecentsHelper
import com.shomer.phone.helpers.applyOwnedKeypadWindow
import com.shomer.phone.helpers.focusItem
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.helpers.PERMISSION_READ_CALL_LOG

/** Notification-only, temporary preview for people who hid the regular History tab. */
internal fun MissedCallActionActivity.showMissedHistoryPreview(onShown: () -> Unit): Boolean {
    val binding = DialogNumberHistoryBinding.inflate(layoutInflater)
    val summary = binding.numberHistorySummary
    if (!hasPermission(PERMISSION_READ_CALL_LOG)) {
        summary.setText(R.string.phone_history_permission_missing)
    } else {
        summary.setText(R.string.port_loading_calls)
    }
    val dialog = runCatching {
        AlertDialog.Builder(this)
            .setTitle(R.string.port_missed_calls_channel)
            .setView(binding.root)
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener { finish() }
            .show()
    }.getOrNull() ?: return false
    dialog.applyOwnedKeypadWindow(this)
    if (!hasPermission(PERMISSION_READ_CALL_LOG)) return true

    RecentsHelper(this).readMissedPreview { result ->
        runOnUiThread {
            if (!dialog.isShowing || isFinishing || isDestroyed) return@runOnUiThread
            val readable = hasPermission(PERMISSION_READ_CALL_LOG)
            val calls = if (readable) result.getOrNull() else null
            if (calls.isNullOrEmpty()) {
                summary.setText(when {
                    !readable -> R.string.phone_history_permission_missing
                    calls == null -> R.string.phone_history_view_failed
                    else -> R.string.port_no_calls_of_kind
                })
                return@runOnUiThread
            }

            summary.beGone()
            val list = binding.numberHistoryList
            val adapter = RecentCallsAdapter(this, recyclerView = list, refreshItemsListener = null,
                showOverflowMenu = false, itemClick = {})
            list.adapter = adapter
            adapter.updateItems(calls) {
                if (!dialog.isShowing || isFinishing || isDestroyed) return@updateItems
                if (!hasPermission(PERMISSION_READ_CALL_LOG)) {
                    list.adapter = null
                    summary.setText(R.string.phone_history_permission_missing)
                    summary.visibility = android.view.View.VISIBLE
                    return@updateItems
                }
                list.focusItem(0, waitForLayout = true)
                onShown() // The caller only acknowledges the calls its card covers, never this list's newer rows.
            }
        }
    }
    return true
}
