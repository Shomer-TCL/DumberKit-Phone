package com.shomer.phone.dialogs

import com.shomer.phone.R
import com.shomer.phone.activities.SimpleActivity
import com.shomer.phone.helpers.DialpadNumberMatch
import com.shomer.phone.helpers.OutgoingDialPolicy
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
        val dial = OutgoingDialPolicy.parse(phone.value) ?: OutgoingDialPolicy.parse(phone.normalizedNumber)
            ?: return@mapNotNull null
        if (smsOnly && (dial.postDial.isNotEmpty() || dial.network.any { it == '*' || it == '#' })) {
            return@mapNotNull null
        }
        // What is shown is exactly what the requested action will receive.
        val label = getPhoneNumberTypeText(phone.type, phone.label)
        dial.dial to if (label.isBlank()) dial.dial else getString(R.string.port_dialpad_number_with_label, dial.dial, label)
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
