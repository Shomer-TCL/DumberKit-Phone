package com.shomer.phone.dialogs

import com.shomer.phone.R
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.helpers.DialpadNumberMatch
import com.shomer.phone.helpers.ContactNumberChoicePolicy
import com.shomer.phone.helpers.DialpadRecipient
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
    chooseContactRecipientNumbers(contact.phoneNumbers.map {
        DialpadRecipient.Number(it.value, it.normalizedNumber, it.type, it.label)
    }, typed, smsOnly, action = action)
}

/** Use the immutable numbers of a captured key selection, not the current adapter row. */
internal fun SimpleActivity.chooseContactRecipientNumbers(
    numbers: List<DialpadRecipient.Number>, typed: String, smsOnly: Boolean,
    onCancel: () -> Unit = {}, action: (String) -> Unit
): DpadRadioGroupDialog? {
    val choices = numbers.mapNotNull { phone ->
        val number = ContactNumberChoicePolicy.resolve(phone.value, phone.normalizedNumber, smsOnly)
            ?: return@mapNotNull null
        // What is shown is exactly what the requested action will receive.
        val label = getPhoneNumberTypeText(phone.type, phone.label.orEmpty())
        number to if (label.isBlank()) number else getString(R.string.port_dialpad_number_with_label, number, label)
    }.distinctBy { it.first }
    return if (choices.isEmpty()) {
        toast(R.string.port_phone_no_action_number)
        onCancel()
        null
    } else if (choices.size == 1) {
        action(choices.single().first)
        null
    } else {
        DpadRadioGroupDialog(this,
            ArrayList(choices.mapIndexed { index, (number, label) -> RadioItem(index, label, number) }),
            DialpadNumberMatch.preferredIndex(typed, choices.map { it.first }),
            R.string.port_dialpad_choose_number,
            cancelCallback = onCancel
        ) { selection ->
            if (!isFinishing && !isDestroyed) action(selection as String)
        }
    }
}
