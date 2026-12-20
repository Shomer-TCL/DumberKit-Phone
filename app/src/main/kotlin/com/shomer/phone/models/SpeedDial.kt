package com.shomer.phone.models

import android.content.Context
import com.shomer.phone.helpers.speedDialDisplaySummary
import org.fossify.commons.extensions.getPhoneNumberTypeText

data class SpeedDial(
    val id: Int,
    var number: String,
    var displayName: String,
    var type: Int? = null,
    var label: String? = null
) {
    fun isValid() = number.trim().isNotEmpty()

    fun getName(context: Context) = if (type != null && label != null) {
        "$displayName - ${context.getPhoneNumberTypeText(type!!, label!!)}"
    } else {
        displayName
    }

    /** The slot-management screens need a label and exactly one number, not the in-call name. */
    internal fun managementSummary(context: Context): String {
        val kind = type
        val customLabel = label
        val typeLabel = if (kind != null && customLabel != null) {
            context.getPhoneNumberTypeText(kind, customLabel)
        } else null
        return speedDialDisplaySummary(displayName, typeLabel, number)
    }
}
