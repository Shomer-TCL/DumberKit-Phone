package com.shomer.phone.helpers

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import org.fossify.commons.extensions.toast
import com.shomer.phone.R
import com.shomer.phone.extensions.config
import com.shomer.phone.models.RecentCall
import com.shomer.phone.services.RecorderService
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A saved call recording. On Android 10 and up it lives only in Music/phone-recordings (no copy in the app): [uri] is
 * its MediaStore entry. On Android 8 and 9 it is a file in the app's own folder. The call history finds it by its
 * name, "20261130_142501_+15551234567.m4a": the number and the start time of the call.
 */
class Recording(val uri: Uri, val name: String, val file: File? = null) {
    override fun equals(other: Any?) = other is Recording && other.uri == uri
    override fun hashCode() = uri.hashCode()
}

/**
 * Records a call to an .m4a file straight into Music/phone-recordings, where file managers and music players find it;
 * nothing is kept inside the app (Android 8 and 9, which have no shared Music entries for apps, keep it in
 * Android/data/<app>/files/recordings).
 * Android lets only system apps hear both sides of a call (VOICE_CALL), so it tries, in order:
 * VOICE_CALL (both sides, system app only), VOICE_COMMUNICATION, then MIC (usually your side; the other side
 * only if it's loud enough, e.g. on speaker). A source that stays silent for the first seconds is dropped for the
 * next one, and the one that worked is remembered for the next call.
 */
object CallRecorder {
    private const val SILENCE_CHECK_MS = 3000L
    private val SOURCES = listOf(
        MediaRecorder.AudioSource.VOICE_CALL,
        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
        MediaRecorder.AudioSource.MIC
    )

    private val handler = Handler(Looper.getMainLooper())
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var entry: Uri? = null
    private var entryFd: ParcelFileDescriptor? = null
    private var number = ""
    var isRecording = false
        private set

    /** When the running recording started (elapsedRealtime), for the timer on the call screen; 0 when none. */
    var startedAt = 0L
        private set
    var onChange: ((Boolean) -> Unit)? = null

    /** Android 8 and 9 only: the app's own folder. */
    private fun folder(context: Context): File {
        val dir = context.getExternalFilesDir("recordings") ?: File(context.filesDir, "recordings")
        dir.mkdirs()
        return dir
    }

    /** Where the recordings go, as the phone's file manager shows it. */
    val MUSIC_FOLDER = Environment.DIRECTORY_MUSIC + "/phone-recordings"

    /**
     * Every recording that is there right now, newest first. A file deleted or moved out of Music/phone-recordings
     * (in a file manager, say) is simply no longer listed. Recordings this app made before it was reinstalled are not
     * listed either: Android shows an app only its own entries.
     */
    fun recordings(context: Context): List<Recording> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return folder(context).listFiles { f -> f.isFile && f.name.endsWith(".m4a") }
                ?.sortedByDescending { it.lastModified() }
                ?.map { Recording(Uri.fromFile(it), it.name, it) } ?: emptyList()
        }
        moveOldOnes(context)
        val found = ArrayList<Recording>()
        try {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? AND " + MediaStore.MediaColumns.IS_PENDING + " = 0",
                arrayOf("$MUSIC_FOLDER%"),
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.getString(1) ?: continue
                    if (!name.endsWith(".m4a")) continue
                    found.add(Recording(ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0)), name))
                }
            }
        } catch (e: Exception) {
        }
        return found.sortedByDescending { startOf(it) }
    }

    /** The recording is still there (not deleted or moved since it was listed). */
    fun exists(context: Context, recording: Recording): Boolean {
        recording.file?.let { return it.exists() }
        return try {
            context.contentResolver.query(recording.uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)
                ?.use { it.moveToFirst() } == true
        } catch (e: Exception) {
            false
        }
    }

    /** The start of a recording, from its name "20261130_142501_+15551234567.m4a". */
    fun startOf(recording: Recording): Long {
        val stamp = recording.name.take(15)
        return try {
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(stamp)?.time ?: recording.file?.lastModified() ?: 0L
        } catch (e: Exception) {
            recording.file?.lastModified() ?: 0L
        }
    }

    /** The number in a recording's name, or "" when it was not known. */
    fun numberOf(recording: Recording): String =
        recording.name.substringBeforeLast('.').split('_').getOrNull(2)?.takeIf { it != "unknown" } ?: ""

    /**
     * The recordings made during these calls: same number (the last 7 digits) and started between 5 seconds
     * before the call and a minute after it ended.
     */
    fun forCalls(context: Context, calls: List<RecentCall>): List<Recording> {
        val all = recordings(context)
        if (all.isEmpty()) {
            return emptyList()
        }
        return all.filter { recording ->
            val tail = numberOf(recording).filter { it.isDigit() }.takeLast(7)
            val start = startOf(recording)
            tail.isNotEmpty() && calls.any { call ->
                call.phoneNumber.filter { it.isDigit() }.takeLast(7) == tail &&
                    start >= call.startTS - 5_000L &&
                    start <= call.startTS + call.duration * 1000L + 60_000L
            }
        }
    }

    /** Deletes the recording itself (the file in Music/phone-recordings). Already gone counts as deleted. */
    fun delete(context: Context, recording: Recording): Boolean {
        recording.file?.let { return !it.exists() || it.delete() }
        return try {
            context.contentResolver.delete(recording.uri, null, null)
            !exists(context, recording)
        } catch (e: Exception) {
            // Android lets an app delete only the entries it made itself
            !exists(context, recording)
        }
    }

    /**
     * Recordings from earlier versions sat in the app's folder with a copy in Music/phone-recordings: the copy stays
     * as the one recording, the one in the app goes (copied over first when there was no copy).
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun moveOldOnes(context: Context) {
        val old = context.getExternalFilesDir("recordings")?.listFiles { f -> f.isFile && f.name.endsWith(".m4a") }
        if (old.isNullOrEmpty()) {
            return
        }
        val resolver = context.contentResolver
        for (file in old) {
            val hasCopy = try {
                resolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.MediaColumns._ID),
                    MediaStore.MediaColumns.DISPLAY_NAME + " = ? AND " + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?",
                    arrayOf(file.name, "$MUSIC_FOLDER%"),
                    null
                )?.use { it.moveToFirst() } == true
            } catch (e: Exception) {
                false
            }
            if (hasCopy || copyToMusic(context, file)) {
                file.delete()
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun copyToMusic(context: Context, file: File): Boolean {
        val resolver = context.contentResolver
        val uri = newEntry(context, file.name) ?: return false
        return try {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            true
        } catch (e: Exception) {
            try {
                resolver.delete(uri, null, null)
            } catch (ignored: Exception) {
            }
            false
        }
    }

    /** A new, still hidden (pending) entry in Music/phone-recordings. */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun newEntry(context: Context, name: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, MUSIC_FOLDER)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return try {
            context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
        } catch (e: Exception) {
            null
        }
    }

    fun describeRecordings(context: Context): String {
        val count = recordings(context).size
        return context.resources.getQuantityString(R.plurals.port_recordings_count, count, count)
    }

    fun sourceName(context: Context, source: Int) = context.getString(
        when (source) {
            MediaRecorder.AudioSource.VOICE_CALL -> R.string.port_source_both
            MediaRecorder.AudioSource.VOICE_COMMUNICATION -> R.string.port_source_voice
            else -> R.string.port_source_mic
        }
    )

    /** Called from the call screen; the recording itself runs in [RecorderService] so it goes on with the screen off. */
    fun toggle(context: Context, callNumber: String) {
        if (isRecording) stop(context) else start(context, callNumber)
    }

    // Permission is actually granted only on supported builds. Being declared
    // in the manifest, or being the default dialer, is not enough.
    fun canRecordCalls(context: Context) = CallPrivileges.canCaptureCallAudio(context)

    fun start(context: Context, callNumber: String) {
        if (isRecording || !canRecordCalls(context)) {
            return
        }
        number = callNumber
        try {
            context.startForegroundService(Intent(context, RecorderService::class.java))
        } catch (e: Exception) {
            context.toast(R.string.port_record_failed)
        }
    }

    fun stop(context: Context) {
        if (isRecording) {
            try {
                context.startService(Intent(context, RecorderService::class.java).setAction(RecorderService.ACTION_STOP))
            } catch (e: Exception) {
                stopNow(context)
            }
        }
    }

    /** Runs inside [RecorderService]. */
    internal fun startNow(context: Context): Boolean {
        if (!canRecordCalls(context)) return false
        val remembered = context.config.recordingSource
        val order = if (remembered in SOURCES) listOf(remembered) + (SOURCES - remembered) else SOURCES
        return tryFrom(context, order)
    }

    private fun tryFrom(context: Context, order: List<Int>): Boolean {
        for ((index, source) in order.withIndex()) {
            if (begin(context, source)) {
                startedAt = android.os.SystemClock.elapsedRealtime()
                isRecording = true
                onChange?.invoke(true)
                context.toast(context.getString(R.string.port_recording_with, sourceName(context, source)))
                val rest = order.drop(index + 1)
                handler.postDelayed({ checkSilence(context, source, rest) }, SILENCE_CHECK_MS)
                return true
            }
        }
        context.toast(R.string.port_record_failed)
        return false
    }

    private fun checkSilence(context: Context, source: Int, rest: List<Int>) {
        val current = recorder ?: return
        val level = try {
            current.maxAmplitude
        } catch (e: Exception) {
            0
        }
        if (level > 0) {
            context.config.recordingSource = source
            return
        }
        if (rest.isEmpty()) {
            return
        }
        // nothing heard: this source is blocked on this phone, try the next one in the same file name
        release(context, deleteFile = true)
        if (!tryFrom(context, rest)) {
            isRecording = false
            startedAt = 0L
            onChange?.invoke(false)
        }
    }

    private fun begin(context: Context, source: Int): Boolean {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val safeNumber = number.filter { it.isDigit() || it == '+' }.ifEmpty { "unknown" }
        val name = "${stamp}_$safeNumber.m4a"
        var target: File? = null
        var uri: Uri? = null
        var fd: ParcelFileDescriptor? = null
        @Suppress("DEPRECATION")
        val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
        return try {
            rec.setAudioSource(source)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioEncodingBitRate(64000)
            rec.setAudioSamplingRate(16000)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                uri = newEntry(context, name) ?: throw IllegalStateException("no Music entry")
                fd = context.contentResolver.openFileDescriptor(uri, "rw") ?: throw IllegalStateException("not writable")
                rec.setOutputFile(fd.fileDescriptor)
            } else {
                target = File(folder(context), name)
                rec.setOutputFile(target.absolutePath)
            }
            rec.prepare()
            rec.start()
            recorder = rec
            file = target
            entry = uri
            entryFd = fd
            true
        } catch (e: Exception) {
            try {
                rec.release()
            } catch (ignored: Exception) {
            }
            try {
                fd?.close()
            } catch (ignored: Exception) {
            }
            target?.delete()
            uri?.let {
                try {
                    context.contentResolver.delete(it, null, null)
                } catch (ignored: Exception) {
                }
            }
            false
        }
    }

    /** Runs inside [RecorderService]. */
    internal fun stopNow(context: Context) {
        handler.removeCallbacksAndMessages(null)
        val wasRecording = isRecording
        release(context, deleteFile = false)
        isRecording = false
        startedAt = 0L
        if (wasRecording) {
            onChange?.invoke(false)
            context.toast(R.string.port_recording_saved)
        }
    }

    /** Ends the recorder; the recording is kept (and shown in Music) unless [deleteFile] or it failed. */
    private fun release(context: Context, deleteFile: Boolean) {
        val rec = recorder
        recorder = null
        var ok = false
        try {
            rec?.stop()
            ok = true
        } catch (ignored: Exception) {
        }
        try {
            rec?.release()
        } catch (ignored: Exception) {
        }
        try {
            entryFd?.close()
        } catch (ignored: Exception) {
        }
        entryFd = null
        val keep = ok && !deleteFile
        entry?.let { uri ->
            try {
                if (keep) {
                    context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                } else {
                    context.contentResolver.delete(uri, null, null)
                }
            } catch (ignored: Exception) {
            }
        }
        entry = null
        if (!keep) {
            file?.delete()
        }
        file = null
    }
}
