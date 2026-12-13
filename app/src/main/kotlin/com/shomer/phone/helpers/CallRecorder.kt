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
import android.provider.CallLog.Calls
import android.util.Base64
import com.shomer.phone.models.HistoryIdentity
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.helpers.PERMISSION_READ_CALL_LOG
import java.security.SecureRandom
import android.telecom.Call
import com.shomer.phone.extensions.getStateCompat
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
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
 * its MediaStore entry. On Android 8 and 9 it is a file in the app's own folder. A new recording can be linked to an
 * exact live history row; older recordings remain available in the recording library.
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
    private var nameNumber: String? = null
    private var callLink: String? = null
    private val startGate = RecordingStartGate<Call> { UUID.randomUUID().toString() }
    private var recordingCall: Call? = null
    private val movingLegacy = AtomicBoolean()
    private val migrationWorker = Executors.newSingleThreadExecutor()
    private fun legacyRecordings(context: Context): List<File> =
        context.getExternalFilesDir("recordings")?.listFiles { f -> f.isFile && f.name.endsWith(".m4a") }
            ?.toList().orEmpty()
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
        if (legacyRecordings(context).isNotEmpty() && movingLegacy.compareAndSet(false, true)) {
            val app = context.applicationContext
            migrationWorker.execute {
                try { moveOldOnes(app) } finally { movingLegacy.set(false) }
            }
        }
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
        // An original that couldn't yet be verified/moved remains accessible.
        found += legacyRecordings(context).map { Recording(Uri.fromFile(it), it.name, it) }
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

    /** Only the complete, unique Android call identity can link a file to a History row. */
    fun forCalls(context: Context, calls: List<RecentCall>): List<Recording> {
        if (!context.hasPermission(PERMISSION_READ_CALL_LOG)) return emptyList()
        val key = recordingKey(context, create = false) ?: return emptyList()
        val all = recordings(context).mapNotNull { file -> RecordingLink.tagFromName(file.name)?.let { it to file } }
        if (all.isEmpty()) return emptyList()
        val fileTags = all.mapTo(hashSetOf()) { it.first }
        val candidates = calls.asSequence().take(256).mapNotNull { call ->
            val origin = call.historyIdentity as? HistoryIdentity.Live ?: return@mapNotNull null
            val number = allowedHistoryNumber(origin) ?: return@mapNotNull null
            val tag = RecordingLink.tag(key, origin.timestamp, origin.accountComponent, origin.accountId, number)
                ?.takeIf { it in fileTags } ?: return@mapNotNull null
            tag to origin
        }.groupBy({ it.first }, { it.second })
        val proved = candidates.asSequence().take(24).mapNotNull { (tag, rows) ->
            rows.distinctBy { it.rowId }.singleOrNull()?.takeIf { stillUnique(context, it) }?.let { tag }
        }.toHashSet()
        return all.filter { it.first in proved }.map { it.second }
    }

    private fun allowedHistoryNumber(row: HistoryIdentity.Live) =
        missedDestination(CallHistoryPolicy.visibleNumber(row.providerNumber, row.presentation))

    private fun stillUnique(context: Context, row: HistoryIdentity.Live): Boolean {
        val number = allowedHistoryNumber(row) ?: return false
        val uri = Calls.CONTENT_URI.buildUpon().appendQueryParameter(Calls.LIMIT_PARAM_KEY, "33").build()
        return runCatching {
            context.contentResolver.query(uri, arrayOf(Calls._ID, Calls.NUMBER, Calls.NUMBER_PRESENTATION),
                "${Calls.DATE} = ? AND ${Calls.PHONE_ACCOUNT_COMPONENT_NAME} = ? AND ${Calls.PHONE_ACCOUNT_ID} = ?",
                arrayOf(row.timestamp.toString(), row.accountComponent ?: return false, row.accountId ?: return false), null)
                ?.use { c ->
                    var visited = 0
                    var matched: Long? = null
                    while (c.moveToNext()) {
                        if (++visited > 32) return@use false
                        val allowed = CallHistoryPolicy.visibleNumber(c.getString(1), c.getInt(2))
                        if (missedDestination(allowed) == number) {
                            if (matched != null) return@use false
                            matched = c.getLong(0)
                        }
                    }
                    matched == row.rowId
                } == true
        }.getOrDefault(false)
    }

    private fun recordingKey(context: Context, create: Boolean): ByteArray? = runCatching {
        val prefs = context.getSharedPreferences("recording_identity", Context.MODE_PRIVATE)
        val stored = prefs.getString("link_key_v1", null)
        if (stored != null) return@runCatching Base64.decode(stored, Base64.NO_WRAP).takeIf { it.size == 32 }
        if (!create) return@runCatching null
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        if (prefs.edit().putString("link_key_v1", Base64.encodeToString(key, Base64.NO_WRAP)).commit()) key else null
    }.getOrNull()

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
        val resolver = context.contentResolver
        for (file in legacyRecordings(context)) {
            runCatching {
                val size = file.length()
                val modified = file.lastModified()
                val original = file.inputStream().use(RecordingSafety::fingerprint)
                if (size <= 0L || original.bytes != size) return@runCatching
                fun matches(uri: Uri): Boolean =
                    runCatching { resolver.openInputStream(uri)?.use(RecordingSafety::fingerprint) == original }.getOrDefault(false)
                val existing = resolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.MediaColumns._ID),
                    MediaStore.MediaColumns.DISPLAY_NAME + " = ? AND " + MediaStore.MediaColumns.RELATIVE_PATH +
                        " = ? AND " + MediaStore.MediaColumns.IS_PENDING + " = 0",
                    arrayOf(file.name, "$MUSIC_FOLDER/"), null)?.use { cursor ->
                    var match = false
                    while (!match && cursor.moveToNext()) {
                        match = matches(ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0)))
                    }
                    match
                } == true
                if ((existing || copyToMusic(context, file, ::matches)) && file.length() == size &&
                    file.lastModified() == modified && file.inputStream().use(RecordingSafety::fingerprint) == original) {
                    file.delete()
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun copyToMusic(context: Context, file: File, matches: (Uri) -> Boolean): Boolean {
        val resolver = context.contentResolver
        val uri = newEntry(context, file.name) ?: return false
        var published = false
        return try {
            checkNotNull(resolver.openOutputStream(uri)).use { out -> file.inputStream().use { it.copyTo(out) } }
            if (!matches(uri)) return false
            published = resolver.update(uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1
            published
        } catch (_: Exception) {
            false
        } finally {
            if (!published) runCatching { resolver.delete(uri, null, null) }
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

    // Permission is actually granted only on supported builds. Being declared
    // in the manifest, or being the default dialer, is not enough.
    fun canRecordCalls(context: Context) = CallPrivileges.canCaptureCallAudio(context)

    internal fun start(context: Context, call: Call): Boolean {
        if (isRecording || !canRecordCalls(context) || !canStartFor(call)) return false
        val token = startGate.issue(call) ?: return false
        return try {
            context.startForegroundService(Intent(context, RecorderService::class.java)
                .putExtra(RecorderService.EXTRA_REQUEST, token))
            true
        } catch (_: Exception) {
            startGate.cancel(token)
            context.toast(R.string.port_record_failed)
            false
        }
    }

    private fun canStartFor(call: Call) =
        CallManager.isPrimaryLive(call) && call.getStateCompat() == Call.STATE_ACTIVE

    private fun ended(call: Call) = !CallManager.isLiveAttached(call) ||
        call.getStateCompat() in setOf(Call.STATE_DISCONNECTING, Call.STATE_DISCONNECTED)

    internal fun onCallTopologyChanged(context: Context) {
        startGate.invalidateIf { !canStartFor(it) }
        if (recordingCall?.let(::ended) == true) stop(context)
    }

    fun stop(context: Context) {
        startGate.clear()
        if (!isRecording) return
        stopNow(context)
        context.stopService(Intent(context, RecorderService::class.java))
    }

    internal fun canStopUnusedService(): Boolean = !isRecording && !startGate.hasPending()
    internal fun abandonStart(token: String?) { if (token != null) startGate.cancel(token) }

    /** Runs inside [RecorderService]. */
    internal fun startNow(context: Context, token: String?): Boolean {
        val call = startGate.take(token, ::canStartFor) ?: return false
        if (isRecording || !canRecordCalls(context)) return false
        val details = call.details
        val caller = callerKey(call)
        val number = missedDestination(caller.address.takeIf { !caller.conference && caller.scheme == "tel" })
            ?.takeIf { it.count(Char::isDigit) >= 3 }
        nameNumber = number
        callLink = details?.accountHandle?.let { account ->
            recordingKey(context, create = true)?.let {
                RecordingLink.tag(it, details.creationTimeMillis, account.componentName.flattenToString(), account.id, number)
            }
        }
        recordingCall = call
        val remembered = context.config.recordingSource
        val order = if (remembered in SOURCES) listOf(remembered) + (SOURCES - remembered) else SOURCES
        return tryFrom(context, order).also {
            if (!it) {
                recordingCall = null
                nameNumber = null
                callLink = null
            }
        }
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
        if (recordingCall?.let(::ended) != false) {
            stop(context)
            return
        }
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
        // Nothing heard: try the next audio source without retaining this failed attempt.
        release(context, deleteFile = true)
        if (!tryFrom(context, rest)) stop(context)
    }

    private fun begin(context: Context, source: Int): Boolean {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val safeNumber = nameNumber ?: "unknown"
        val unique = UUID.randomUUID().toString().replace("-", "")
        val link = callLink?.let { "r1${it}_" }.orEmpty()
        val name = "${stamp}_${safeNumber}_$link$unique.m4a"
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
                val candidate = File(folder(context), name)
                check(candidate.createNewFile())
                target = candidate
                rec.setOutputFile(candidate.absolutePath)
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
        recordingCall = null
        nameNumber = null
        callLink = null
        val wasRecording = isRecording
        val result = release(context, deleteFile = false)
        isRecording = false
        startedAt = 0L
        if (wasRecording) {
            onChange?.invoke(false)
            context.toast(if (result == RecordingSaveOutcome.SAVED) R.string.port_recording_saved
                else R.string.phone_recording_save_unverified)
        }
    }

    /** Publish only completed data. Keep a successfully stopped but unverified pending item for recovery. */
    private fun release(context: Context, deleteFile: Boolean): RecordingSaveOutcome {
        val rec = recorder
        val uri = entry
        val target = file
        val descriptor = entryFd
        recorder = null
        entry = null
        entryFd = null
        file = null
        val stopped = rec != null && runCatching { rec.stop() }.isSuccess
        val recorderClosed = rec != null && runCatching { rec.release() }.isSuccess
        val descriptorClosed = runCatching { descriptor?.close() }.isSuccess
        if (deleteFile || !stopped) {
            if (uri != null) runCatching { context.contentResolver.delete(uri, null, null) }
            if (target != null) runCatching { target.delete() }
        }
        return RecordingSaveOutcome.finish(deleteFile, stopped, recorderClosed && descriptorClosed, hasBytes = {
            if (uri != null) runCatching {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize > 0 } == true
            }.getOrDefault(false)
            else target?.let { it.isFile && it.length() > 0 } == true
        }, publish = {
            if (uri == null) target != null
            else runCatching {
                context.contentResolver.update(uri,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1
            }.getOrDefault(false)
        })
    }
}
