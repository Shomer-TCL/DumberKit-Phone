package org.fossify.phone.helpers

import android.content.Context
import android.content.Intent
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.fossify.commons.extensions.toast
import org.fossify.phone.R
import org.fossify.phone.extensions.config
import org.fossify.phone.services.RecorderService
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records a call to an .m4a file in the app's own folder (Android/data/<app>/files/recordings).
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
        release(deleteFile = false)
        isRecording = false
        if (wasRecording) {
            onChange?.invoke(false)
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
