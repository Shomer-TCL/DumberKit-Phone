package com.shomer.phone.dialogs

import android.os.SystemClock
import android.view.KeyEvent
import androidx.appcompat.app.AlertDialog
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.TAB_CALL_HISTORY
import org.fossify.commons.helpers.TAB_CONTACTS
import org.fossify.commons.helpers.TAB_FAVORITES
import org.fossify.commons.views.MyAppCompatCheckbox
import com.shomer.phone.R
import com.shomer.phone.databinding.DialogManageVisibleTabsBinding
import com.shomer.phone.extensions.config
import com.shomer.phone.helpers.HomeShortcutPress
import com.shomer.phone.helpers.OpeningDigitKey
import com.shomer.phone.helpers.SoftKeys
import com.shomer.phone.helpers.applyOwnedKeypadWindow

class ManageVisibleTabsDialog(val activity: BaseSimpleActivity) {
    private val binding by activity.viewBinding(DialogManageVisibleTabsBinding::inflate)
    private val tabs = LinkedHashMap<Int, Int>()

    init {
        tabs.apply {
            put(TAB_CONTACTS, R.id.manage_visible_tabs_contacts)
            put(TAB_FAVORITES, R.id.manage_visible_tabs_favorites)
            put(TAB_CALL_HISTORY, R.id.manage_visible_tabs_call_history)
        }

        val showTabs = activity.config.showTabs
        for ((key, value) in tabs) {
            binding.root.findViewById<MyAppCompatCheckbox>(value).isChecked = showTabs and key != 0
        }

        val cancelPress = HomeShortcutPress<Unit>()
        activity.getAlertDialogBuilder()
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .apply {
                activity.setupDialogStuff(binding.root, this) { dialog ->
                    dialog.applyOwnedKeypadWindow(activity)
                    val decor = dialog.window?.decorView
                    val observer = decor?.viewTreeObserver
                    val windowFocus = android.view.ViewTreeObserver.OnWindowFocusChangeListener { focused ->
                        if (!focused) cancelPress.reset()
                    }
                    observer?.addOnWindowFocusChangeListener(windowFocus)
                    dialog.setOnDismissListener {
                        cancelPress.reset()
                        if (observer?.isAlive == true) observer.removeOnWindowFocusChangeListener(windowFocus)
                    }
                    dialog.setOnKeyListener { _, keyCode, event ->
                        if (!SoftKeys.isLeft(keyCode)) {
                            if (event.action == KeyEvent.ACTION_DOWN) cancelPress.reset()
                            false
                        } else {
                            val key = OpeningDigitKey.from(event)
                            val active = dialog.isShowing && decor?.hasWindowFocus() == true
                            when (event.action) {
                                KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) {
                                    cancelPress.arm(key, event.eventTime, Unit, active, event.isCanceled)
                                }
                                KeyEvent.ACTION_UP -> if (cancelPress.release(
                                    key, event.eventTime, SystemClock.uptimeMillis(), Unit, active, event.isCanceled
                                )) dialog.cancel()
                            }
                            // An unmatched release must not fall through to the generic Left-close handler.
                            true
                        }
                    }
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        if (dialogConfirmed()) dialog.dismiss()
                        else {
                            activity.toast(R.string.phone_visible_tabs_choose_one)
                            binding.manageVisibleTabsContacts.requestFocusFromTouch()
                        }
                    }
                }
            }
    }

    private fun dialogConfirmed(): Boolean {
        var result = 0
        for ((key, value) in tabs) {
            if (binding.root.findViewById<MyAppCompatCheckbox>(value).isChecked) {
                result += key
            }
        }

        if (result == 0) return false
        activity.config.showTabs = result
        return true
    }
}
