package com.shomer.phone.helpers

import android.provider.CallLog.Calls

/** Both history surfaces show the same kinds of missed calls. */
internal fun isMissedHistoryType(type: Int): Boolean =
    type == Calls.MISSED_TYPE || type == Calls.REJECTED_TYPE
