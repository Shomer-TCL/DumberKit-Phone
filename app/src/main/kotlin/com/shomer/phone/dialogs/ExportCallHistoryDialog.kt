package com.shomer.phone.dialogs

import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.getCurrentFormattedDateTime
import org.fossify.commons.extensions.isAValidFilename
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.value
import com.shomer.phone.R
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.databinding.DialogExportCallHistoryBinding
import com.shomer.phone.helpers.ExportFilenameIssue
import com.shomer.phone.helpers.applyOwnedKeypadWindow
import com.shomer.phone.helpers.exportFilenameIssue

class ExportCallHistoryDialog(val activity: SimpleActivity, callback: (filename: String) -> Unit) {
    init {
        val binding = DialogExportCallHistoryBinding.inflate(activity.layoutInflater)
        val input = binding.exportCallHistoryFilename
        val field = binding.exportCallHistoryFilenameHint
        input.setText("call_history_${activity.getCurrentFormattedDateTime()}")
        input.imeOptions = EditorInfo.IME_ACTION_DONE
        input.doAfterTextChanged { field.error = null }

        activity.getAlertDialogBuilder()
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .apply {
                activity.setupDialogStuff(binding.root, this, R.string.export_call_history) { dialog ->
                    dialog.applyOwnedKeypadWindow(activity)

                    fun submit() {
                        if (!dialog.isShowing || activity.isFinishing || activity.isDestroyed) return
                        val filename = input.value
                        val issue = exportFilenameIssue(filename) { it.isAValidFilename() }
                        if (issue == null) {
                            dialog.dismiss()
                            callback(filename)
                        } else {
                            field.error = activity.getString(when (issue) {
                                ExportFilenameIssue.EMPTY -> R.string.empty_name
                                ExportFilenameIssue.INVALID -> R.string.invalid_name
                            })
                            input.requestFocusFromTouch()
                        }
                    }

                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit() }
                    input.setOnEditorActionListener { _, action, _ ->
                        if (action != EditorInfo.IME_ACTION_DONE) false else {
                            submit()
                            true
                        }
                    }
                }
            }
    }
}
