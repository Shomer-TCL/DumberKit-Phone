package com.shomer.phone.helpers

import android.provider.CallLog.Calls

/** Speech labels describe the provider's existing categories; unknown types have no label. */
internal enum class HistoryRowState {
    INCOMING, OUTGOING, MISSED, REJECTED;

    companion object {
        fun fromCallType(type: Int): HistoryRowState? = when (type) {
            Calls.INCOMING_TYPE -> INCOMING
            Calls.OUTGOING_TYPE -> OUTGOING
            Calls.MISSED_TYPE -> MISSED
            Calls.REJECTED_TYPE -> REJECTED
            else -> null
        }
    }
}
