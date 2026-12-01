package org.fossify.phone.dialogs

import android.app.Activity
import android.text.InputType
import org.fossify.commons.extensions.addBlockedNumber
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.deleteBlockedNumber
import org.fossify.commons.extensions.getBlockedNumbers
import org.fossify.commons.extensions.isDefaultDialer
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.BlockedNumber
import org.fossify.commons.models.RadioItem
import org.fossify.phone.R

/**
 * The blocked numbers, worked with keys only: add a number, block everyone who isn't in the contacts or hides their
 * number, and pick a blocked number to unblock it. Android keeps the list (the same one other phone apps see), so
 * only the default phone app may change it.
 */
class BlockedNumbersDialog(val activity: Activity, val focusId: Int = ADD) {
    companion object {
        private const val ADD = -1
        private const val UNKNOWN = -2
        private const val HIDDEN = -3
    }

    init {
        if (!activity.isDefaultDialer()) {
            activity.toast(R.string.port_blocking_needs_default)
        } else {
            ensureBackgroundThread {
                val numbers = try {
                    activity.getBlockedNumbers()
                } catch (e: Exception) {
                    ArrayList()
                }
                activity.runOnUiThread { show(numbers) }
            }
        }
    }

    private fun show(numbers: ArrayList<BlockedNumber>) {
        if (activity.isFinishing || activity.isDestroyed) {
            return
        }

        val config = activity.baseConfig
        val items = arrayListOf(
            RadioItem(ADD, activity.getString(R.string.port_block_add)),
            RadioItem(UNKNOWN, onOff(R.string.port_block_unknown, config.blockUnknownNumbers)),
            RadioItem(HIDDEN, onOff(R.string.port_block_hidden, config.blockHiddenNumbers))
        )
        numbers.forEachIndexed { index, blocked ->
            val name = blocked.contactName
            items.add(RadioItem(index, if (name.isNullOrEmpty()) blocked.number else "${blocked.number} ($name)"))
        }

        DpadRadioGroupDialog(activity, items, focusId, R.string.manage_blocked_numbers) { picked ->
            when (val id = picked as Int) {
                ADD -> addNumber()
                UNKNOWN -> {
                    config.blockUnknownNumbers = !config.blockUnknownNumbers
                    BlockedNumbersDialog(activity, UNKNOWN)
                }

                HIDDEN -> {
                    config.blockHiddenNumbers = !config.blockHiddenNumbers
                    BlockedNumbersDialog(activity, HIDDEN)
                }

                else -> numbers.getOrNull(id)?.let { askUnblock(it) }
            }
        }
    }

    private fun onOff(labelId: Int, on: Boolean) =
        "${activity.getString(labelId)}: ${activity.getString(if (on) R.string.port_on else R.string.port_off)}"

    private fun addNumber() {
        DpadTextInputDialog(activity, R.string.port_block_add, inputType = InputType.TYPE_CLASS_PHONE) { number ->
            ensureBackgroundThread {
                val added = try {
                    activity.addBlockedNumber(number)
                } catch (e: Exception) {
                    false
                }
                activity.runOnUiThread {
                    activity.toast(if (added) R.string.port_blocked_done else R.string.port_block_failed)
                    BlockedNumbersDialog(activity)
                }
            }
        }
    }

    private fun askUnblock(blocked: BlockedNumber) {
        val items = arrayListOf(
            RadioItem(0, activity.getString(R.string.port_unblock)),
            RadioItem(1, activity.getString(org.fossify.commons.R.string.cancel))
        )
        DpadRadioGroupDialog(activity, items, -1, R.string.manage_blocked_numbers, cancelCallback = { BlockedNumbersDialog(activity) }) {
            if (it == 0) {
                ensureBackgroundThread {
                    try {
                        activity.deleteBlockedNumber(blocked.number)
                    } catch (ignored: Exception) {
                    }
                    activity.runOnUiThread { BlockedNumbersDialog(activity) }
                }
            } else {
                BlockedNumbersDialog(activity)
            }
        }
    }
}

