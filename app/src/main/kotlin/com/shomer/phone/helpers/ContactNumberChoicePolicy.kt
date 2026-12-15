package com.shomer.phone.helpers

/** Resolve the exact dial/SMS destination before presenting the choice to the user. */
internal object ContactNumberChoicePolicy {
    fun resolve(value: String?, normalized: String?, smsOnly: Boolean = false): String? {
        val number = OutgoingDialPolicy.parse(value) ?: OutgoingDialPolicy.parse(normalized) ?: return null
        if (smsOnly && (number.postDial.isNotEmpty() || number.network.any { it == '*' || it == '#' })) return null
        return number.dial
    }
}
