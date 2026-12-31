package com.shomer.phone.helpers

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.VoicemailContract
import android.telecom.PhoneAccount
import android.telecom.TelecomManager
import com.shomer.phone.R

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

    fun list(context: Context): List<Voicemail> = load(context).getOrDefault(emptyList())

    /** Distinguishes an inaccessible provider from a successfully loaded empty list. */
    internal fun load(context: Context): Result<List<Voicemail>> = runCatching {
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
        checkNotNull(context.contentResolver.query(
                VoicemailContract.Voicemails.CONTENT_URI,
                columns,
                "${VoicemailContract.Voicemails.DELETED} = 0",
                null,
                "${VoicemailContract.Voicemails.DATE} DESC"
            )).use { cursor ->
                while (result.size < 500 && cursor.moveToNext()) {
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
        result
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

    private fun hasExactIdentity(context: Context, voicemail: Voicemail): Boolean =
        context.contentResolver.query(voicemail.uri,
            arrayOf(VoicemailContract.Voicemails.DATE, VoicemailContract.Voicemails.NUMBER,
                VoicemailContract.Voicemails.SOURCE_PACKAGE), null, null, null)?.use {
            it.moveToFirst() && it.getLong(0) == voicemail.date && it.getString(1).orEmpty() == voicemail.number &&
                it.getString(2).orEmpty() == voicemail.sourcePackage
        } == true

    fun markRead(context: Context, voicemail: Voicemail): Boolean = runCatching {
        if (!hasExactIdentity(context, voicemail)) return false
        val values = ContentValues().apply { put(VoicemailContract.Voicemails.IS_READ, 1) }
        context.contentResolver.update(voicemail.uri, values, null, null) == 1
    }.getOrDefault(false)

    fun delete(context: Context, voicemail: Voicemail): Boolean = runCatching {
        hasExactIdentity(context, voicemail) && context.contentResolver.delete(voicemail.uri, null, null) == 1
    }.getOrDefault(false)

    /** Target only the recorded voicemail source; no unscoped broadcast on missing source. */
    fun requestDownload(context: Context, voicemail: Voicemail): Boolean = runCatching {
        if (voicemail.sourcePackage.isBlank() || !hasExactIdentity(context, voicemail)) return false
        context.sendBroadcast(Intent(VoicemailContract.ACTION_FETCH_VOICEMAIL, voicemail.uri)
            .setPackage(voicemail.sourcePackage))
        true
    }.getOrDefault(false)

    /** Dials the voicemail number of the SIM (the same as holding 1). */
    fun callVoicemail(context: Context, account: android.telecom.PhoneAccountHandle? = null): Boolean {
        if (context.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) return false
        return try {
            val telecomManager = context.getSystemService(TelecomManager::class.java)
            telecomManager.placeCall(Uri.fromParts(PhoneAccount.SCHEME_VOICEMAIL, "", null), Bundle().apply {
                if (account != null) putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, account)
            })
            true
        } catch (e: Exception) {
            false
        }
    }
}
