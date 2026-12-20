package com.shomer.phone.models

import com.shomer.phone.extensions.getDayCode

/**
 * Used at displaying recent calls.
 * For contacts with multiple numbers specify the number and type
 */
@kotlinx.serialization.Serializable
data class RecentCall(
    val id: Int,
    val phoneNumber: String,
    val name: String,
    val photoUri: String,
    val startTS: Long,
    val duration: Int,
    val type: Int,
    val simID: Int,
    val simColor: Int,
    val specificNumber: String,
    val specificType: String,
    val isUnknownNumber: Boolean,
    val groupedCalls: MutableList<RecentCall>? = null,
    @kotlinx.serialization.Transient val historyIdentity: HistoryIdentity? = null,
) : CallLogItem() {
    val dayCode = startTS.getDayCode()

    fun doesContainPhoneNumber(text: String): Boolean {
        if (isUnknownNumber) return false
        val query = com.shomer.phone.helpers.CallHistoryPolicy.digitsForSearch(text) ?: return false
        return com.shomer.phone.helpers.CallHistoryPolicy.digitsForSearch(phoneNumber)?.contains(query) == true
    }
}
