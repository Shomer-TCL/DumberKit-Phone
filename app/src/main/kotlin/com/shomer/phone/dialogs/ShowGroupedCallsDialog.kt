package com.shomer.phone.dialogs

import com.shomer.phone.R
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.adapters.RecentCallsAdapter
import com.shomer.phone.databinding.DialogShowGroupedCallsBinding
import com.shomer.phone.helpers.applyOwnedKeypadWindow
import com.shomer.phone.helpers.cancelDpadFocusRetry
import com.shomer.phone.helpers.focusItem
import com.shomer.phone.models.RecentCall
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.setupDialogStuff

/** Read-only Details for the selected call or group. */
internal class ShowGroupedCallsDialog(activity: SimpleActivity, recentCalls: List<RecentCall>) {
    init {
        val binding = DialogShowGroupedCallsBinding.inflate(activity.layoutInflater)
        val list = binding.selectGroupedCallsList
        val adapter = RecentCallsAdapter(activity, recyclerView = list,
            refreshItemsListener = null, showOverflowMenu = false, itemClick = {})
        list.adapter = adapter

        activity.getAlertDialogBuilder()
            .setPositiveButton(android.R.string.ok, null)
            .apply {
                activity.setupDialogStuff(binding.root, this, R.string.show_call_details) { dialog ->
                    dialog.applyOwnedKeypadWindow(activity)
                    dialog.setOnDismissListener { list.cancelDpadFocusRetry() }
                    adapter.updateItems(recentCalls) {
                        if (recentCalls.isNotEmpty() && dialog.isShowing && !activity.isFinishing &&
                            !activity.isDestroyed) {
                            // Keep a focus anchor while the first row is being laid out.
                            list.requestFocusFromTouch()
                            list.focusItem(0, waitForLayout = true)
                        }
                    }
                }
            }
    }
}
