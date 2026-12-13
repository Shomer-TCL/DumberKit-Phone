package com.shomer.phone.helpers

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.shomer.phone.R
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.UUID
import java.io.InputStream
import java.io.OutputStream

/**
 * Export and import without the system file picker (keypad phones often have none, or one that needs a touch screen).
 * The user picks a place from a short keypad list; files are written there and the import lists the matching files
 * found there, newest first.
 *
 * Android 10 and later let an app write ordinary files only into Download and Documents, and show it only the files
 * there that it wrote itself. The app folder (Android/data/<this app>/files) has no such limit, so a file copied in
 * by USB can be imported from there.
 */
object PortFiles {
    const val LOCATION_DOWNLOAD = 1
    const val LOCATION_DOCUMENTS = 2
    const val LOCATION_APP_FOLDER = 3

    class Found(val name: String, val uri: Uri)

    fun locationNameRes(location: Int): Int = when (location) {
        LOCATION_DOCUMENTS -> R.string.port_location_documents
        LOCATION_APP_FOLDER -> R.string.port_location_app_folder
        else -> R.string.port_location_download
    }

    /** The place shown to the user after an export, e.g. "Download/calls.json". */
    fun shownPath(context: Context, location: Int, name: String): String = when (location) {
        LOCATION_APP_FOLDER -> (appFolder(context)?.absolutePath ?: "") + "/" + name
        else -> relativeDir(location) + "/" + name
    }

    /** A file name this import can read, by extension, ignoring case. */
    fun matches(name: String, extension: String): Boolean = name.lowercase().endsWith("." + extension.lowercase())

    /** A safe file name with the extension added once. */
    fun fileName(base: String, extension: String): String {
        val clean = base.trim().map { if (it == '/' || it == '\\' || it.isISOControl()) '_' else it }
            .joinToString("").take(140).ifEmpty { "export" }
        return if (matches(clean, extension)) clean else "$clean.$extension"
    }

    data class Written<T>(val name: String, val result: T)

    /** Create a distinct export; don't replace the previous copy on a failed write. */
    fun <T> writeSafely(
        context: Context, location: Int, name: String, mime: String, write: (OutputStream) -> T
    ): Written<T> {
        require(name.length in 1..180 && '/' !in name && name != "." && name != "..")
        if (location == LOCATION_APP_FOLDER || !mediaStoreUsable()) {
            val dir = if (location == LOCATION_APP_FOLDER || Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                checkNotNull(appFolder(context))
            } else {
                @Suppress("DEPRECATION")
                Environment.getExternalStoragePublicDirectory(relativeDir(location))
            }
            check(dir.isDirectory || dir.mkdirs())
            val destination = File(dir, uniqueName(name) { File(dir, it).exists() })
            val temporary = File.createTempFile(".phone-export-", ".part", dir)
            try {
                val result = FileOutputStream(temporary).use { stream ->
                    write(stream).also { stream.flush(); stream.fd.sync() }
                }
                Files.move(temporary.toPath(), destination.toPath())
                return Written(destination.name, result)
            } finally {
                temporary.delete()
            }
        }
        val resolver = context.contentResolver
        val used = list(context, location, "").mapTo(hashSetOf()) { it.name }
        val selected = uniqueName(name) { it in used }
        val uri = checkNotNull(resolver.insert(collection(location), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, selected)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir(location))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        var published = false
        try {
            val result = checkNotNull(resolver.openOutputStream(uri, "w")).use { output ->
                write(output).also { output.flush() }
            }
            check(resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null) == 1)
            published = true
            val actual = runCatching {
                resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            }.getOrNull() ?: selected
            return Written(actual, result)
        } finally {
            if (!published) runCatching { resolver.delete(uri, null, null) }
        }
    }

    private fun uniqueName(name: String, exists: (String) -> Boolean): String {
        if (!exists(name)) return name
        val relative = name.lastIndexOf('.')
        val prefix = if (relative > 0) name.substring(0, relative) else name
        val suffix = if (relative > 0) name.substring(relative) else ""
        return generateSequence { "${prefix.take(140)}-${UUID.randomUUID().toString().take(10)}$suffix" }
            .first { !exists(it) }
    }

    fun readBoundedText(input: InputStream, maxBytes: Int): String {
        require(maxBytes > 0)
        val saved = ByteArrayOutputStream(minOf(maxBytes, 8192))
        val buffer = ByteArray(8192)
        input.use { reader ->
            while (true) {
                val count = reader.read(buffer)
                if (count < 0) break
                if (count == 0) {
                    val b = reader.read()
                    if (b < 0) break
                    if (saved.size() == maxBytes) throw FileTooLarge()
                    saved.write(b)
                } else {
                    if (count > maxBytes - saved.size()) throw FileTooLarge()
                    saved.write(buffer, 0, count)
                }
            }
        }
        return saved.toByteArray().decodeToString(throwOnInvalidSequence = true)
    }

    class FileTooLarge : IllegalArgumentException()

    fun openForRead(context: Context, found: Found): InputStream? = try {
        context.contentResolver.openInputStream(found.uri)
    } catch (e: Exception) {
        null
    }

    /** Files in [location] ending in [extension] (every file when it is empty), newest first. */
    fun list(context: Context, location: Int, extension: String): List<Found> {
        val out = ArrayList<Found>()
        if (location == LOCATION_APP_FOLDER || !mediaStoreUsable()) {
            val dir = if (location == LOCATION_APP_FOLDER || Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appFolder(context)
            } else {
                @Suppress("DEPRECATION")
                Environment.getExternalStoragePublicDirectory(relativeDir(location))
            }
            dir?.listFiles()
                ?.filter { it.isFile && (extension.isEmpty() || matches(it.name, extension)) }
                ?.sortedByDescending { it.lastModified() }
                ?.forEach { out += Found(it.name, Uri.fromFile(it)) }
            return out
        }

        try {
            val col = collection(location)
            val prefix = relativeDir(location) + "/"
            context.contentResolver.query(
                col,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                arrayOf(prefix),
                MediaStore.MediaColumns.DATE_MODIFIED + " DESC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    if (extension.isEmpty() || matches(name, extension)) {
                        out += Found(name, Uri.withAppendedPath(col, c.getLong(0).toString()))
                    }
                }
            }
        } catch (e: Exception) {
        }
        return out
    }

    private fun mediaStoreUsable() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    private fun appFolder(context: Context): File? = context.getExternalFilesDir(null)

    private fun relativeDir(location: Int): String = when (location) {
        LOCATION_DOCUMENTS -> Environment.DIRECTORY_DOCUMENTS
        else -> Environment.DIRECTORY_DOWNLOADS
    }

    private fun collection(location: Int): Uri = when {
        location == LOCATION_DOWNLOAD && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
        else -> MediaStore.Files.getContentUri("external")
    }
}
