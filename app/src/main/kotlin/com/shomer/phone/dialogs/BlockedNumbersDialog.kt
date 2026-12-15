package com.shomer.phone.dialogs

import android.app.Activity
import android.app.role.RoleManager
import android.os.Build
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
import com.shomer.phone.R
import com.shomer.phone.helpers.BlockedListFocus

/**
 * The blocked numbers, worked with keys only: add a number, block everyone who isn't in the contacts or hides their
 * number, and pick a blocked number to unblock it. Android keeps the list (the same one other phone apps see), so
 * only the default phone app may change it.
 */
internal class BlockedNumbersDialog(
    val activity: Activity,
    private val focusId: Int = ADD,
    private val rowFocus: BlockedListFocus? = null,
) {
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
                } catch (_: Exception) {
                    null
                }
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    when {
                        !activity.isDefaultDialer() -> activity.toast(R.string.port_blocking_needs_default)
                        numbers == null -> showLoadFailure()
                        else -> show(numbers)
                    }
                }
            }
        }
    }

    private fun showLoadFailure() {
        val retry = 0
        val cancel = 1
        val options = arrayListOf(
            RadioItem(retry, activity.getString(R.string.phone_blocked_list_retry)),
            RadioItem(cancel, activity.getString(org.fossify.commons.R.string.cancel))
        )
        DpadRadioGroupDialog(activity, options, retry, R.string.phone_blocked_list_unavailable) {
            if (it == retry) BlockedNumbersDialog(activity, focusId, rowFocus)
        }
    }

    private fun show(numbers: ArrayList<BlockedNumber>) {
        if (activity.isFinishing || activity.isDestroyed) {
            return
        }

        val config = activity.baseConfig
        val items = arrayListOf(
            RadioItem(ADD, activity.getString(R.string.port_block_add)),
            RadioItem(UNKNOWN, if (screeningActive()) onOff(R.string.port_block_unknown, config.blockUnknownNumbers)
                else activity.getString(R.string.phone_screening_needs_role)),
            RadioItem(HIDDEN, activity.getString(R.string.phone_screening_hidden_unavailable))
        )
        numbers.forEachIndexed { index, blocked ->
            val name = blocked.contactName
            items.add(RadioItem(index, if (name.isNullOrEmpty()) blocked.number else "${blocked.number} ($name)"))
        }

        val focusedItem = rowFocus?.restore(numbers) { it.id } ?: focusId
        DpadRadioGroupDialog(activity, items, focusedItem, R.string.manage_blocked_numbers) { picked ->
            when (val id = picked as Int) {
                ADD -> addNumber()
                UNKNOWN -> {
                    if (screeningActive()) {
                        config.blockUnknownNumbers = !config.blockUnknownNumbers
                        BlockedNumbersDialog(activity, UNKNOWN)
                    } else {
                        val launched = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) runCatching {
                            val roles = activity.getSystemService(RoleManager::class.java)
                            if (roles?.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) == true) {
                                activity.startActivity(roles.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING))
                                true
                            } else false
                        }.getOrDefault(false) else false
                        if (!launched) activity.toast(R.string.phone_screening_needs_role)
                    }
                }

                HIDDEN -> {
                    activity.toast(R.string.phone_screening_hidden_unavailable)
                    BlockedNumbersDialog(activity, HIDDEN)
                }

                else -> numbers.getOrNull(id)?.let { askUnblock(it, BlockedListFocus(it.id, id)) }
            }
        }
    }

    private fun screeningActive(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
        runCatching { activity.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_CALL_SCREENING) == true }
            .getOrDefault(false)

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

    private fun askUnblock(blocked: BlockedNumber, focus: BlockedListFocus) {
        val reopen: () -> Unit = {
            if (!activity.isFinishing && !activity.isDestroyed) BlockedNumbersDialog(activity, rowFocus = focus)
        }

        val unblock = 0
        val cancel = 1
        val items = arrayListOf(
            RadioItem(unblock, activity.getString(R.string.port_unblock)),
            RadioItem(cancel, activity.getString(org.fossify.commons.R.string.cancel))
        )
        // A second OK must not silently remove a block; put initial focus on Cancel.
        DpadRadioGroupDialog(activity, items, cancel, R.string.manage_blocked_numbers, cancelCallback = reopen) {
            if (it == unblock) {
                ensureBackgroundThread {
                    try {
                        activity.deleteBlockedNumber(blocked.number)
                    } catch (ignored: Exception) {
                    }
                    activity.runOnUiThread { reopen() }
                }
            } else {
                reopen()
            }
        }
    }
}

