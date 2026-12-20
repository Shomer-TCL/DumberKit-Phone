package com.shomer.phone.helpers

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.helpers.PERMISSION_READ_CALL_LOG
import org.fossify.commons.helpers.PERMISSION_READ_CONTACTS
import com.shomer.phone.R
import com.shomer.phone.models.HistoryIdentity
import com.shomer.phone.models.RecentCall

/** Local, bounded history. Archived identities cannot enter Android's live deletion API. */
class CallArchive private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "call_archive.db", null, 2) {

    companion object {
        private const val TABLE = "history_v2"
        private const val MAX_ROWS = 20_000
        internal val providerAndArchiveLock = Any()
        @Volatile private var instance: CallArchive? = null

        fun get(context: Context): CallArchive =
            instance ?: synchronized(this) { instance ?: CallArchive(context).also { instance = it } }
    }

    private val appContext = context.applicationContext

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS $TABLE (
                _id INTEGER PRIMARY KEY AUTOINCREMENT, sys_id INTEGER NOT NULL, date INTEGER NOT NULL,
                number TEXT NOT NULL, number_key TEXT NOT NULL, name TEXT NOT NULL, duration INTEGER NOT NULL,
                type INTEGER NOT NULL, account_component TEXT NOT NULL, account_id TEXT NOT NULL,
                presentation INTEGER NOT NULL, sim_id INTEGER NOT NULL, sim_color INTEGER NOT NULL,
                legacy INTEGER NOT NULL DEFAULT 0,
                UNIQUE(sys_id,date,number,type,account_component,account_id,presentation,legacy)
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS history_v2_order ON $TABLE(date DESC,_id DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS history_v2_number ON $TABLE(number_key,date DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            onCreate(db)
            // V1 omitted presentation. Retain anonymous dates/types/durations, never recover
            // a caller identity by guessing whether its old provider entry was restricted.
            db.execSQL("""
                INSERT OR IGNORE INTO $TABLE
                    (sys_id,date,number,number_key,name,duration,type,account_component,account_id,
                     presentation,sim_id,sim_color,legacy)
                SELECT log_id,date,'','','',COALESCE(duration,0),COALESCE(type,0),'',
                       COALESCE(account,''),0,-1,-1,1
                FROM calls ORDER BY date DESC LIMIT $MAX_ROWS
            """.trimIndent())
            db.execSQL("DROP TABLE calls")
        }
    }

    /** Input has already passed the current private-source and caller-presentation policy. */
    fun preserve(live: List<RecentCall>, keyFor: (String) -> String?) {
        if (!appContext.hasPermission(PERMISSION_READ_CALL_LOG) || live.isEmpty()) return
        synchronized(providerAndArchiveLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                for (call in live) {
                    val origin = call.historyIdentity as? HistoryIdentity.Live ?: continue
                    val number = call.phoneNumber.takeUnless { call.isUnknownNumber }.orEmpty()
                    val values = ContentValues().apply {
                        put("sys_id", origin.rowId)
                        put("date", origin.timestamp)
                        put("number", number)
                        put("number_key", keyFor(number).orEmpty())
                        put("name", if (number.isEmpty()) "" else call.name)
                        put("duration", call.duration)
                        put("type", origin.type)
                        put("account_component", origin.accountComponent.orEmpty())
                        put("account_id", origin.accountId.orEmpty())
                        put("presentation", origin.presentation)
                        put("sim_id", call.simID)
                        put("sim_color", call.simColor)
                        put("legacy", 0)
                    }
                    if (db.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_IGNORE) == -1L) {
                        db.update(TABLE, values, "sys_id = ? AND date = ? AND type = ? AND account_component = ? AND account_id = ? AND presentation = ? AND number = ? AND legacy = 0",
                            arrayOf(origin.rowId.toString(), origin.timestamp.toString(), origin.type.toString(),
                                origin.accountComponent.orEmpty(), origin.accountId.orEmpty(), origin.presentation.toString(), number))
                    }
                    db.delete(TABLE, "legacy = 1 AND sys_id = ? AND date = ? AND type = ? AND account_id = ?",
                        arrayOf(origin.rowId.toString(), origin.timestamp.toString(), origin.type.toString(), origin.accountId.orEmpty()))
                }
                db.execSQL("DELETE FROM $TABLE WHERE _id IN (SELECT _id FROM $TABLE ORDER BY date DESC,_id DESC LIMIT -1 OFFSET $MAX_ROWS)")
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    fun getCalls(numberKey: String? = null, limit: Int = 500, offset: Int = 0): List<RecentCall> {
        if (!appContext.hasPermission(PERMISSION_READ_CALL_LOG)) return emptyList()
        val result = ArrayList<RecentCall>()
        val contactsAllowed = appContext.hasPermission(PERMISSION_READ_CONTACTS)
        readableDatabase.query(TABLE, null, if (numberKey != null) "number_key = ?" else null,
            numberKey?.let { arrayOf(it) }, null, null, "date DESC,_id DESC",
            "${offset.coerceAtLeast(0)},${limit.coerceIn(1, MAX_ROWS)}").use { c ->
            fun value(column: String) = c.getString(c.getColumnIndexOrThrow(column)).orEmpty()
            while (c.moveToNext()) {
                val id = c.getLong(c.getColumnIndexOrThrow("_id"))
                val number = value("number")
                val presentation = value("presentation").toInt()
                val unknown = CallHistoryPolicy.visibleNumber(number, presentation) == null
                val type = value("type").toInt()
                val accountId = value("account_id").ifEmpty { null }
                val accountComponent = value("account_component").ifEmpty { null }
                result.add(RecentCall(
                    id = Int.MIN_VALUE + (id % 500_000_000).toInt(),
                    phoneNumber = if (unknown) "" else number,
                    name = if (unknown) appContext.getString(R.string.unknown) else if (!contactsAllowed) number
                        else value("name").ifEmpty { number },
                    photoUri = "",
                    startTS = value("date").toLong(),
                    duration = value("duration").toInt(),
                    type = type,
                    simID = value("sim_id").toInt(),
                    simColor = value("sim_color").toInt(),
                    specificNumber = "", specificType = "",
                    isUnknownNumber = unknown,
                    historyIdentity = HistoryIdentity.Archived(id, value("sys_id").toLong(), accountComponent,
                        accountId, presentation)
                ))
            }
        }
        return result
    }

    internal fun deleteArchived(identity: HistoryIdentity.Archived): Int =
        writableDatabase.delete(TABLE, "_id = ?", arrayOf(identity.rowId.toString()))

    internal fun deleteMirror(identity: HistoryIdentity.Live, number: String): Int =
        writableDatabase.delete(TABLE, "sys_id = ? AND date = ? AND type = ? AND account_component = ? AND account_id = ? AND presentation = ? AND number = ? AND legacy = 0",
            arrayOf(identity.rowId.toString(), identity.timestamp.toString(), identity.type.toString(),
                identity.accountComponent.orEmpty(), identity.accountId.orEmpty(), identity.presentation.toString(), number))

    fun clear(): Int = writableDatabase.delete(TABLE, null, null)
}
