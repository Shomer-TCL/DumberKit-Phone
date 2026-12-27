package com.shomer.phone.dialogs

import android.app.Activity
import android.view.ViewGroup
import android.widget.RadioButton
import android.widget.RadioGroup
import androidx.appcompat.app.AlertDialog
import org.fossify.commons.databinding.DialogRadioGroupBinding
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.onGlobalLayout
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.models.RadioItem
import com.shomer.phone.theme.shomerLook
import com.shomer.phone.helpers.applyDpadFocusHighlight
import com.shomer.phone.helpers.applyOwnedKeypadWindow

/**
 * Same as Commons' RadioGroupDialog, but usable with keys: every option is one full-width D-pad stop with a clear
 * highlight, and the selected option (or the first one) has the focus when the dialog opens.
 */
class DpadRadioGroupDialog(
    val activity: Activity,
    val items: ArrayList<RadioItem>,
    val checkedItemId: Int = -1,
    val titleId: Int = 0,
    showOKButton: Boolean = false,
    val cancelCallback: (() -> Unit)? = null,
    /** Shown faint. They can still be picked, so the caller can say why they don't work now. */
    val faintItemIds: Set<Int> = emptySet(),
    val callback: (newValue: Any) -> Unit
) {
    private var dialog: AlertDialog? = null
    private var wasInit = false
    private var selectedItemId = -1

    internal fun dismiss() = dialog?.dismiss()
    internal fun isShowing(): Boolean = dialog?.isShowing == true

    init {
        val view = DialogRadioGroupBinding.inflate(activity.layoutInflater, null, false)
        val buttons = ArrayList<RadioButton>()
        view.dialogRadioGroup.apply {
            for (i in 0 until items.size) {
                val radioButton = (activity.layoutInflater.inflate(org.fossify.commons.R.layout.radio_button, null) as RadioButton).apply {
                    text = items[i].title
                    isChecked = items[i].id == checkedItemId
                    id = i
                    isFocusable = true
                    applyDpadFocusHighlight()
                    setOnClickListener { itemSelected(i) }
                }

                if (items[i].id == checkedItemId) {
                    selectedItemId = i
                }

                buttons.add(radioButton)
                addView(radioButton, RadioGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }

        val builder = activity.getAlertDialogBuilder()
            .setOnCancelListener { cancelCallback?.invoke() }

        if (selectedItemId != -1 && showOKButton) {
            builder.setPositiveButton(org.fossify.commons.R.string.ok) { _, _ -> itemSelected(selectedItemId) }
        }

        builder.apply {
            activity.setupDialogStuff(view.root, this, titleId) { alertDialog ->
                dialog = alertDialog
                // after Commons has set its own text colors
                buttons.filterIndexed { index, _ -> items[index].id in faintItemIds }
                    .forEach { it.setTextColor(faintColor(it.currentTextColor)) }
                alertDialog.applyOwnedKeypadWindow(activity)
            }
        }

        view.dialogRadioHolder.onGlobalLayout {
            val focusTarget = buttons.getOrNull(selectedItemId) ?: buttons.firstOrNull()
            focusTarget?.requestFocusFromTouch()
            if (selectedItemId != -1) {
                view.dialogRadioHolder.scrollY = view.dialogRadioGroup.findViewById<RadioButton>(selectedItemId).bottom - view.dialogRadioHolder.height
            }
        }

        wasInit = true
    }

    private fun itemSelected(checkedId: Int) {
        if (wasInit) {
            val value = items[checkedId].value
            dialog?.dismiss()
            callback(value)
        }
    }

    private fun faintColor(text: Int): Int {
        val look = activity.shomerLook()
        return if (look.shomer) look.hint else text and 0x00FFFFFF or FAINT_ALPHA
    }

    private companion object {
        const val FAINT_ALPHA = 0x80000000.toInt()
    }
}
