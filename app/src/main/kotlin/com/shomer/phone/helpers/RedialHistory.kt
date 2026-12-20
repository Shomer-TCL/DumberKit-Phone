package com.shomer.phone.helpers

import android.annotation.SuppressLint
import android.content.Context
import android.provider.CallLog.Calls
import com.shomer.phone.extensions.isEmergencyNumberHere
import org.fossify.commons.extensions.getBlockedNumbers
import org.fossify.commons.extensions.isNumberBlocked

/** Small call-log-only lookup; no contacts, grouping, or archive synchronization. Run off the UI thread. */
internal object RedialHistory {
    @SuppressLint("MissingPermission")
    fun lastOutgoing(context: Context): String? {
        val blocked = context.getBlockedNumbers()
        val columns = arrayOf(Calls.NUMBER, Calls.TYPE, Calls.NUMBER_PRESENTATION)
        return context.contentResolver.query(
            Calls.CONTENT_URI,
            columns,
            "${Calls.TYPE} = ?",
            arrayOf(Calls.OUTGOING_TYPE.toString()),
            "${Calls.DATE} DESC, ${Calls._ID} DESC"
        )?.use { cursor ->
            val entries = sequence {
                while (cursor.moveToNext()) {
                    yield(RedialEntry(cursor.getString(0), cursor.getInt(1), cursor.getInt(2)))
                }
            }
            RedialPolicy.lastOutgoing(entries) {
                context.isEmergencyNumberHere(it) || context.isNumberBlocked(it, blocked)
            }
        }
    }
}
