package com.shomer.phone.dialogs

import com.shomer.phone.R
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.helpers.DialpadNumberMatch
import org.fossify.commons.extensions.getPhoneNumberTypeText
import org.fossify.commons.extensions.toast
import org.fossify.commons.models.RadioItem
import org.fossify.commons.models.contacts.Contact

/** Number-changing actions use the selected exact destination, never an implicit primary. */
internal fun SimpleActivity.chooseContactNumber(
    contact: Contact,
    typed: String = "",
    smsOnly: Boolean = false,
    action: (String) -> Unit
) {
    val choices = contact.phoneNumbers.mapNotNull { phone ->
        val number = phone.normalizedNumber.ifBlank { phone.value }.trim()
        if (number.isBlank() || (smsOnly && !SMS_NUMBER.matches(number))) null else {
            val shown = phone.value.ifBlank { number }
            val label = getPhoneNumberTypeText(phone.type, phone.label)
            number to if (label.isBlank()) shown else getString(R.string.port_dialpad_number_with_label, shown, label)
        }
    }.distinctBy { it.first }
    if (choices.isEmpty()) {
        toast(R.string.port_phone_no_action_number)
    } else if (choices.size == 1) {
        action(choices.single().first)
    } else {
        DpadRadioGroupDialog(this,
            ArrayList(choices.mapIndexed { index, (number, label) -> RadioItem(index, label, number) }),
            DialpadNumberMatch.preferredIndex(typed, choices.map { it.first }),
            R.string.port_dialpad_choose_number
        ) { selection ->
            if (!isFinishing && !isDestroyed) action(selection as String)
        }
    }
}

private val SMS_NUMBER = Regex("""\+?[0-9][0-9 .()-]{0,39}""")
