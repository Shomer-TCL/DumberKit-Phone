package com.shomer.phone.helpers

import android.provider.VoicemailContract

/**
 * Snapshot of immutable provider identity, beyond its local row ID. Provider rows can be replaced
 * by synchronization, and equal caller/time values can occur on different SIMs or sources.
 * Do not serialize or log this snapshot. A parameterized predicate accompanies the exact row URI.
 */
data class ProviderVoicemailIdentity(
    val date: Long, val number: String?, val source: String?, val sourceData: String?,
    val accountComponent: String?, val accountId: String?
) {
    internal data class Selection(val clause: String, val arguments: Array<String>)

    internal fun selection(): Selection {
        val columns = listOf(
            VoicemailContract.Voicemails.DATE to date.toString(),
            VoicemailContract.Voicemails.NUMBER to number,
            VoicemailContract.Voicemails.SOURCE_PACKAGE to source,
            VoicemailContract.Voicemails.SOURCE_DATA to sourceData,
            VoicemailContract.Voicemails.PHONE_ACCOUNT_COMPONENT_NAME to accountComponent,
            VoicemailContract.Voicemails.PHONE_ACCOUNT_ID to accountId
        )
        val clauses = columns.map { (column, value) ->
            if (value == null) "$column IS NULL" else "$column = ?"
        } + "${VoicemailContract.Voicemails.DELETED} = 0"
        return Selection(clauses.joinToString(" AND "), columns.mapNotNull { it.second }.toTypedArray())
    }

    override fun toString(): String = "ProviderVoicemailIdentity(redacted)"
}
