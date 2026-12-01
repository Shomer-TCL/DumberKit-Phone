package org.fossify.phone.dialogs

import android.app.Activity
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.models.RadioItem
import org.fossify.phone.R
import org.fossify.phone.extensions.config

/** A text box in a dialog, for writing a message with the keypad; OK gives the text back. */
class DpadTextInputDialog(
    val activity: Activity,
    val titleId: Int,
    val text: String = "",
    val allowEmpty: Boolean = false,
    val inputType: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
    val callback: (String) -> Unit
) {
    init {
        val margin = activity.resources.getDimensionPixelSize(org.fossify.commons.R.dimen.activity_margin)
        val input = EditText(activity).apply {
            setText(text)
            setSelection(text.length)
            inputType = this@DpadTextInputDialog.inputType
            maxLines = 4
        }
        val holder = FrameLayout(activity).apply {
            setPadding(margin, margin, margin, 0)
            addView(input)
        }

        activity.getAlertDialogBuilder()
            .setPositiveButton(org.fossify.commons.R.string.ok) { _, _ ->
                val result = input.text.toString().trim()
                if (result.isNotEmpty() || allowEmpty) {
                    callback(result)
                }
            }
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .apply {
                activity.setupDialogStuff(holder, this, titleId) { dialog ->
                    input.requestFocus()
                    dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
                }
            }
    }
}

/** Picks one of the quick replies, or "Write a message" for a new one. */
class QuickReplyPickerDialog(val activity: Activity, val cancelCallback: (() -> Unit)? = null, val callback: (String) -> Unit) {
    init {
        val replies = activity.config.quickReplies
        val items = ArrayList(replies.mapIndexed { index, reply -> RadioItem(index, reply) })
        items.add(RadioItem(replies.size, activity.getString(R.string.port_write_message)))
        DpadRadioGroupDialog(activity, items, -1, R.string.port_decline_with_message, cancelCallback = cancelCallback) {
            val index = it as Int
            if (index < replies.size) {
                callback(replies[index])
            } else {
                DpadTextInputDialog(activity, R.string.port_write_message) { text -> callback(text) }
            }
        }
    }
}

/** Settings: change the quick replies, one at a time. */
class EditQuickRepliesDialog(val activity: Activity) {
    init {
        val replies = activity.config.quickReplies
        val items = ArrayList(replies.mapIndexed { index, reply -> RadioItem(index, reply) })
        DpadRadioGroupDialog(activity, items, -1, R.string.port_quick_replies) {
            val index = it as Int
            DpadTextInputDialog(activity, R.string.port_edit_quick_reply, replies[index]) { text ->
                activity.config.quickReplies = replies.toMutableList().also { list -> list[index] = text }
                EditQuickRepliesDialog(activity)
            }
        }
    }
}
