package org.fossify.phone.helpers

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaRecorder
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import org.fossify.commons.extensions.toast
import org.fossify.phone.R
import org.fossify.phone.extensions.config
import org.fossify.phone.models.RecentCall
import org.fossify.phone.services.RecorderService
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records a call to an .m4a file in the app's own folder (Android/data/<app>/files/recordings); when it is saved, a
 * copy also goes to Music/phone-recordings, where file managers and music players find it.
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
    private var number = ""
    var isRecording = false
        private set

    /** When the running recording started (elapsedRealtime), for the timer on the call screen; 0 when none. */
    var startedAt = 0L
        private set
    var onChange: ((Boolean) -> Unit)? = null

    fun folder(context: Context): File {
        val dir = context.getExternalFilesDir("recordings") ?: File(context.filesDir, "recordings")
        dir.mkdirs()
        return dir
    }

    fun recordings(context: Context): List<File> {
        return folder(context).listFiles { f -> f.isFile && f.name.endsWith(".m4a") }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
    }

    /** Where the copies go, as the phone's file manager shows it. */
    val MUSIC_FOLDER = Environment.DIRECTORY_MUSIC + "/phone-recordings"

    /** The start of a recording, from its name "20261130_142501_+15551234567.m4a"; else when it was last written. */
    fun startOf(file: File): Long {
        val stamp = file.name.take(15)
        return try {
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(stamp)?.time ?: file.lastModified()
        } catch (e: Exception) {
            file.lastModified()
        }
    }

    /** The number in a recording's name, or "" when it was not known. */
    fun numberOf(file: File): String = file.nameWithoutExtension.split('_').getOrNull(2)?.takeIf { it != "unknown" } ?: ""

    /**
     * The recordings made during these calls: same number (the last 7 digits) and started between 5 seconds
     * before the call and a minute after it ended.
     */
    fun forCalls(context: Context, calls: List<RecentCall>): List<File> {
        val all = recordings(context)
        if (all.isEmpty()) {
            return emptyList()
        }
        return all.filter { file ->
            val tail = numberOf(file).filter { it.isDigit() }.takeLast(7)
            val start = startOf(file)
            tail.isNotEmpty() && calls.any { call ->
                call.phoneNumber.filter { it.isDigit() }.takeLast(7) == tail &&
                    start >= call.startTS - 5_000L &&
                    start <= call.startTS + call.duration * 1000L + 60_000L
            }
        }
    }

    /** Deletes a recording and its copy in Music/phone-recordings. */
    fun delete(context: Context, file: File): Boolean {
        deleteMusicCopy(context, file.name)
        return !file.exists() || file.delete()
    }

    private fun copyToMusic(context: Context, file: File) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !file.exists()) {
            return
        }
        val appContext = context.applicationContext
        Thread {
            val resolver = appContext.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, "audio/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, MUSIC_FOLDER)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = try {
                resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            } catch (e: Exception) {
                null
            } ?: return@Thread
            try {
                resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                try {
                    resolver.delete(uri, null, null)
                } catch (ignored: Exception) {
                }
            }
        }.start()
    }

    private fun deleteMusicCopy(context: Context, name: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return
        }
        try {
            // Android only lets an app delete the copies it made itself; one from before a reinstall stays
            context.contentResolver.delete(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                MediaStore.MediaColumns.DISPLAY_NAME + " = ? AND " + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?",
                arrayOf(name, "$MUSIC_FOLDER%")
            )
        } catch (ignored: Exception) {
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

    fun start(context: Context, callNumber: String) {
        if (isRecording) {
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
        release(deleteFile = true)
        if (!tryFrom(context, rest)) {
            isRecording = false
            startedAt = 0L
            onChange?.invoke(false)
        }
    }

    private fun begin(context: Context, source: Int): Boolean {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val safeNumber = number.filter { it.isDigit() || it == '+' }.ifEmpty { "unknown" }
        val target = File(folder(context), "${stamp}_$safeNumber.m4a")
        @Suppress("DEPRECATION")
        val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
        return try {
            rec.setAudioSource(source)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioEncodingBitRate(64000)
            rec.setAudioSamplingRate(16000)
            rec.setOutputFile(target.absolutePath)
            rec.prepare()
            rec.start()
            recorder = rec
            file = target
            true
        } catch (e: Exception) {
            try {
                rec.release()
            } catch (ignored: Exception) {
            }
            target.delete()
            false
        }
    }

    /** Runs inside [RecorderService]. */
    internal fun stopNow(context: Context) {
        handler.removeCallbacksAndMessages(null)
        val wasRecording = isRecording
        val saved = file
        release(deleteFile = false)
        isRecording = false
        startedAt = 0L
        if (wasRecording) {
            onChange?.invoke(false)
            if (saved != null && saved.exists()) {
                copyToMusic(context, saved)
            }
            context.toast(R.string.port_recording_saved)
        }
    }

    private fun release(deleteFile: Boolean) {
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
        if (deleteFile || !ok) {
            file?.delete()
        }
        file = null
    }
}
