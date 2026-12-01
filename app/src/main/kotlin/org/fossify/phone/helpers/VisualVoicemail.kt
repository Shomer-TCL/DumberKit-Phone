package org.fossify.phone.helpers

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.VoicemailContract
import android.telecom.PhoneAccount
import android.telecom.TelecomManager
import org.fossify.phone.R

/**
 * Visual voicemail: the voicemails Android's voicemail store holds. The carrier's visual voicemail service (a part
 * of Android that talks to the carrier over mobile data) fills it; many carriers and prepaid plans don't offer it,
 * and then the list stays empty and calling voicemail is the way to hear messages.
 */
object VisualVoicemail {
    data class Voicemail(
        val id: Long,
        val number: String,
        val date: Long,
        val durationSeconds: Long,
        val isRead: Boolean,
        val hasContent: Boolean,
        val transcription: String,
        val sourcePackage: String
    ) {
        val uri: Uri get() = ContentUris.withAppendedId(VoicemailContract.Voicemails.CONTENT_URI, id)
    }

    /** Newest first. Empty when there are none or Android doesn't let the app read them (not the default phone app). */
    fun list(context: Context): List<Voicemail> {
        val columns = arrayOf(
            VoicemailContract.Voicemails._ID,
            VoicemailContract.Voicemails.NUMBER,
            VoicemailContract.Voicemails.DATE,
            VoicemailContract.Voicemails.DURATION,
            VoicemailContract.Voicemails.IS_READ,
            VoicemailContract.Voicemails.HAS_CONTENT,
            VoicemailContract.Voicemails.TRANSCRIPTION,
            VoicemailContract.Voicemails.SOURCE_PACKAGE
        )
        val result = ArrayList<Voicemail>()
        try {
            context.contentResolver.query(
                VoicemailContract.Voicemails.CONTENT_URI,
                columns,
                "${VoicemailContract.Voicemails.DELETED} = 0",
                null,
                "${VoicemailContract.Voicemails.DATE} DESC"
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    result.add(
                        Voicemail(
                            id = cursor.getLong(0),
                            number = cursor.getString(1) ?: "",
                            date = cursor.getLong(2),
                            durationSeconds = cursor.getLong(3),
                            isRead = cursor.getInt(4) == 1,
                            hasContent = cursor.getInt(5) == 1,
                            transcription = cursor.getString(6) ?: "",
                            sourcePackage = cursor.getString(7) ?: ""
                        )
                    )
                }
            }
        } catch (ignored: Exception) {
        }
        return result
    }

    /** Whether a visual voicemail service has set itself up on this phone (says nothing about each carrier's plan). */
    fun isServiceActive(context: Context): Boolean {
        return try {
            context.contentResolver.query(
                VoicemailContract.Status.CONTENT_URI,
                arrayOf(VoicemailContract.Status.CONFIGURATION_STATE),
                null, null, null
            )?.use { cursor ->
                var active = false
                while (cursor.moveToNext()) {
                    if (cursor.getInt(0) == VoicemailContract.Status.CONFIGURATION_STATE_OK) {
                        active = true
                    }
                }
                active
            } ?: false
        } catch (e: Exception) {
            false
        }
    }

    fun describe(context: Context): String {
        val all = list(context)
        return when {
            all.isNotEmpty() -> context.getString(R.string.port_voicemail_count, all.size, all.count { !it.isRead })
            isServiceActive(context) -> context.getString(R.string.port_voicemail_empty)
            else -> context.getString(R.string.port_voicemail_not_offered)
        }
    }

    fun markRead(context: Context, voicemail: Voicemail) {
        try {
            val values = ContentValues().apply { put(VoicemailContract.Voicemails.IS_READ, 1) }
            context.contentResolver.update(voicemail.uri, values, null, null)
        } catch (ignored: Exception) {
        }
    }

    fun delete(context: Context, voicemail: Voicemail): Boolean {
        return try {
            context.contentResolver.delete(voicemail.uri, null, null) > 0
        } catch (e: Exception) {
            false
        }
    }

    /** Asks the carrier's service to download a voicemail whose sound isn't on the phone yet. */
    fun requestDownload(context: Context, voicemail: Voicemail) {
        try {
            val intent = Intent(VoicemailContract.ACTION_FETCH_VOICEMAIL, voicemail.uri)
            if (voicemail.sourcePackage.isNotEmpty()) {
                intent.setPackage(voicemail.sourcePackage)
            }
            context.sendBroadcast(intent)
        } catch (ignored: Exception) {
        }
    }

    /** Dials the voicemail number of the SIM (the same as holding 1). */
    fun callVoicemail(context: Context): Boolean {
        return try {
            val telecomManager = context.getSystemService(TelecomManager::class.java)
            telecomManager.placeCall(Uri.fromParts(PhoneAccount.SCHEME_VOICEMAIL, "", null), Bundle())
            true
        } catch (e: Exception) {
            false
        }
    }
}
