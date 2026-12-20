package com.shomer.phone.dialogs

import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.extensions.beGoneIf
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.*
import com.shomer.phone.R
import com.shomer.phone.databinding.DialogChangeSortingBinding
import com.shomer.phone.extensions.config
import com.shomer.phone.helpers.ContactSortDraft
import com.shomer.phone.helpers.applyOwnedKeypadWindow

class ChangeSortingDialog(val activity: BaseSimpleActivity, private val showCustomSorting: Boolean = false, private val callback: () -> Unit) {
    private val binding by activity.viewBinding(DialogChangeSortingBinding::inflate)

    private val config = activity.config

    init {
        val draft = ContactSortDraft(config.sorting, SORT_BY_CUSTOM, SORT_DESCENDING,
            showCustomSorting, config.isCustomOrderSelected)
        setupSortRadio(draft.selectedField)
        setupOrderRadio(draft.descending)

        activity.getAlertDialogBuilder()
            .setPositiveButton(R.string.ok) { _, _ -> dialogConfirmed(draft) }
            .setNegativeButton(R.string.cancel, null)
            .apply {
                activity.setupDialogStuff(binding.root, this, R.string.sort_by) { dialog ->
                    dialog.applyOwnedKeypadWindow(activity)
                }
            }
    }

    private fun setupSortRadio(field: Int) {
        binding.apply {
            sortingDialogRadioSorting.setOnCheckedChangeListener { _, checkedId ->
                val isCustomSorting = checkedId == sortingDialogRadioCustom.id
                sortingDialogRadioOrder.beGoneIf(isCustomSorting)
                divider.beGoneIf(isCustomSorting)
            }

            val sortBtn = when {
                field and SORT_BY_FIRST_NAME != 0 -> sortingDialogRadioFirstName
                field and SORT_BY_MIDDLE_NAME != 0 -> sortingDialogRadioMiddleName
                field and SORT_BY_SURNAME != 0 -> sortingDialogRadioSurname
                field and SORT_BY_FULL_NAME != 0 -> sortingDialogRadioFullName
                field and SORT_BY_CUSTOM != 0 -> sortingDialogRadioCustom
                else -> sortingDialogRadioDateCreated
            }
            sortBtn.isChecked = true

            sortingDialogRadioCustom.beGoneIf(!showCustomSorting)
        }
    }

    private fun setupOrderRadio(descending: Boolean) {
        val button = if (descending) binding.sortingDialogRadioDescending else binding.sortingDialogRadioAscending
        button.isChecked = true
    }

    private fun dialogConfirmed(draft: ContactSortDraft) {
        val field = when (binding.sortingDialogRadioSorting.checkedRadioButtonId) {
            R.id.sorting_dialog_radio_first_name -> SORT_BY_FIRST_NAME
            R.id.sorting_dialog_radio_middle_name -> SORT_BY_MIDDLE_NAME
            R.id.sorting_dialog_radio_surname -> SORT_BY_SURNAME
            R.id.sorting_dialog_radio_full_name -> SORT_BY_FULL_NAME
            R.id.sorting_dialog_radio_custom -> SORT_BY_CUSTOM
            else -> SORT_BY_DATE_CREATED
        }
        val picked = draft.select(field,
            binding.sortingDialogRadioOrder.checkedRadioButtonId == R.id.sorting_dialog_radio_descending)
        picked.regularSort?.let { config.sorting = it }
        picked.customFavorites?.let { config.isCustomOrderSelected = it }

        callback()
    }
}
