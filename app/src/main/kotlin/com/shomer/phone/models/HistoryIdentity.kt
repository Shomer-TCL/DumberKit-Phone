package com.shomer.phone.models

/** Provider row IDs and archive row IDs have separate namespaces and are never interchangeable. */
sealed interface HistoryIdentity {
    data class Live(
        val rowId: Long,
        val timestamp: Long,
        val providerNumber: String?,
        val accountComponent: String?,
        val accountId: String?,
        val presentation: Int,
        val type: Int,
        val presentationWasNull: Boolean = false,
    ) : HistoryIdentity

    data class Archived(
        val rowId: Long, val originalSystemId: Long, val accountComponent: String?,
        val accountId: String?, val presentation: Int
    ) : HistoryIdentity
}
