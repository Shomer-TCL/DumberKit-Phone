package com.shomer.phone.dialogs

import android.telecom.PhoneAccountHandle
import android.view.ViewGroup
import android.widget.RadioButton
import android.widget.RadioGroup
import androidx.appcompat.app.AlertDialog
import com.shomer.phone.R
import com.shomer.phone.databinding.DialogSelectSimBinding
import com.shomer.phone.helpers.applyDpadFocusHighlight
import com.shomer.phone.helpers.applyOwnedKeypadWindow
import com.shomer.phone.models.SIMAccount
import org.fossify.commons.activities.BaseSimpleActivity

/** Selected handles come from a validated caller snapshot and are rechecked at placement. */
internal class SelectSIMDialog(
    activity: BaseSimpleActivity,
    choices: List<SIMAccount>,
    number: String,
    onCancel: () -> Unit,
    onSelected: (PhoneAccountHandle, Boolean) -> Unit
) {
    private val binding = DialogSelectSimBinding.inflate(activity.layoutInflater)
    private var selected = false
    lateinit var dialog: AlertDialog
        private set

    init {
        val buttons = ArrayList<RadioButton>()
        binding.selectSimRememberHolder.apply {
            isFocusable = true
            applyDpadFocusHighlight()
            setOnClickListener { binding.selectSimRemember.toggle() }
        }
        for (account in choices) {
            val radio = (activity.layoutInflater.inflate(R.layout.radio_button, null) as RadioButton).apply {
                text = account.label
                id = android.view.View.generateViewId()
                isFocusable = true
                applyDpadFocusHighlight()
                setOnClickListener {
                    if (!selected) {
                        selected = true
                        onSelected(account.handle, binding.selectSimRemember.isChecked)
                        dialog.dismiss()
                    }
                }
            }
            buttons.add(radio)
            binding.selectSimRadioGroup.addView(radio,
                RadioGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        dialog = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.port_call_choose_account_for, number))
            .setView(binding.root).setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnDismissListener { if (!selected) onCancel() }
        dialog.show()
        dialog.applyOwnedKeypadWindow(activity)
        buttons.firstOrNull()?.requestFocusFromTouch()
    }
}
