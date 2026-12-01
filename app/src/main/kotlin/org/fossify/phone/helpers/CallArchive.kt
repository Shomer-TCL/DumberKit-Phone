package org.fossify.phone.helpers

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.provider.CallLog.Calls
import android.telephony.PhoneNumberUtils
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.helpers.PERMISSION_READ_CALL_LOG
import org.fossify.phone.extensions.getAvailableSIMCardLabels
import org.fossify.phone.models.RecentCall

/**
 * The phone's own call log keeps only the last few hundred calls. This keeps a copy of every call in the app's
 * own small database, so older calls stay visible. Deleting calls in the app deletes them here too.
 */
class CallArchive private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "call_archive.db"
        private const val DB_VERSION = 1
        private const val TABLE = "calls"
        private const val COL_LOG_ID = "log_id"
        private const val COL_NUMBER = "number"
        private const val COL_NAME = "name"
        private const val COL_DATE = "date"
        private const val COL_DURATION = "duration"
        private const val COL_TYPE = "type"
        private const val COL_ACCOUNT = "account"

        @Volatile
        private var instance: CallArchive? = null

        fun get(context: Context): CallArchive =
            instance ?: synchronized(this) { instance ?: CallArchive(context).also { instance = it } }
    }

    private val appContext = context.applicationContext

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE $TABLE ($COL_LOG_ID INTEGER, $COL_NUMBER TEXT NOT NULL, $COL_NAME TEXT, $COL_DATE INTEGER NOT NULL, " +
                "$COL_DURATION INTEGER, $COL_TYPE INTEGER, $COL_ACCOUNT TEXT, PRIMARY KEY($COL_NUMBER, $COL_DATE))"
        )
        db.execSQL("CREATE INDEX idx_${TABLE}_date ON $TABLE($COL_DATE)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    /** Copies every call the phone's log holds now; calls already kept are only refreshed. Call it off the main thread. */
    @SuppressLint("MissingPermission")
    fun sync() {
        if (!appContext.hasPermission(PERMISSION_READ_CALL_LOG)) {
            return
        }

        val projection = arrayOf(Calls._ID, Calls.NUMBER, Calls.CACHED_NAME, Calls.DATE, Calls.DURATION, Calls.TYPE, Calls.PHONE_ACCOUNT_ID)
        val cursor = try {
            appContext.contentResolver.query(Calls.CONTENT_URI, projection, null, null, null)
        } catch (e: Exception) {
            null
        } ?: return

        val db = writableDatabase
        db.beginTransaction()
        try {
            cursor.use {
                while (it.moveToNext()) {
                    val number = it.getString(1).orEmpty()
                    val values = ContentValues().apply {
                        put(COL_LOG_ID, it.getLong(0))
                        put(COL_NUMBER, number)
                        put(COL_NAME, it.getString(2).orEmpty())
                        put(COL_DATE, it.getLong(3))
                        put(COL_DURATION, it.getInt(4))
                        put(COL_TYPE, it.getInt(5))
                        put(COL_ACCOUNT, it.getString(6).orEmpty())
                    }
                    db.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_REPLACE)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Every kept call, newest first, or only those of one number. */
    fun getCalls(number: String? = null): List<RecentCall> {
        val simByAccount = try {
            appContext.getAvailableSIMCardLabels().associateBy { it.handle.id }
        } catch (e: Exception) {
            emptyMap()
        }

        val result = ArrayList<RecentCall>()
        readableDatabase.query(TABLE, null, null, null, null, null, "$COL_DATE DESC").use { cursor ->
            val iLogId = cursor.getColumnIndexOrThrow(COL_LOG_ID)
            val iNumber = cursor.getColumnIndexOrThrow(COL_NUMBER)
            val iName = cursor.getColumnIndexOrThrow(COL_NAME)
            val iDate = cursor.getColumnIndexOrThrow(COL_DATE)
            val iDuration = cursor.getColumnIndexOrThrow(COL_DURATION)
            val iType = cursor.getColumnIndexOrThrow(COL_TYPE)
            val iAccount = cursor.getColumnIndexOrThrow(COL_ACCOUNT)
            while (cursor.moveToNext()) {
                val callNumber = cursor.getString(iNumber).orEmpty()
                if (number != null && !PhoneNumberUtils.compare(callNumber, number)) {
                    continue
                }

                val unknown = callNumber.isBlank() || callNumber == "-1"
                val sim = simByAccount[cursor.getString(iAccount)]
                result.add(
                    RecentCall(
                        id = cursor.getInt(iLogId),
                        phoneNumber = callNumber,
                        name = cursor.getString(iName).orEmpty().ifEmpty { callNumber },
                        photoUri = "",
                        startTS = cursor.getLong(iDate),
                        duration = cursor.getInt(iDuration),
                        type = cursor.getInt(iType),
                        simID = sim?.id ?: -1,
                        simColor = sim?.color ?: -1,
                        specificNumber = "",
                        specificType = "",
                        isUnknownNumber = unknown
                    )
                )
            }
        }
        return result
    }

    /** The phone's calls plus the kept ones it no longer has, newest first. */
    fun mergeWith(logCalls: List<RecentCall>, number: String? = null): List<RecentCall> {
        val known = logCalls.map { it.startTS }.toHashSet()
        val older = try {
            getCalls(number).filter { it.startTS !in known }
        } catch (e: Exception) {
            emptyList()
        }
        return (logCalls + older).sortedByDescending { it.startTS }
    }

    fun removeByLogIds(ids: List<Int>) {
        val db = writableDatabase
        ids.chunked(50).forEach { chunk ->
            db.delete(TABLE, "$COL_LOG_ID IN (${chunk.joinToString(",") { "?" }})", chunk.map { it.toString() }.toTypedArray())
        }
    }

    fun clear() {
        writableDatabase.delete(TABLE, null, null)
    }

    fun count(): Long = android.database.DatabaseUtils.queryNumEntries(readableDatabase, TABLE)
}
