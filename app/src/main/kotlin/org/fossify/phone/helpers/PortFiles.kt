package org.fossify.phone.helpers

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.fossify.phone.R
import java.io.File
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
        val clean = base.trim().replace('/', '_').ifEmpty { "export" }
        return if (matches(clean, extension)) clean else "$clean.$extension"
    }

    /** Opens [name] in [location] for writing, replacing this app's earlier file of that name. Null when it failed. */
    fun openForWrite(context: Context, location: Int, name: String, mime: String): OutputStream? = try {
        if (location == LOCATION_APP_FOLDER || !mediaStoreUsable()) {
            val dir = if (location == LOCATION_APP_FOLDER || Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appFolder(context)
            } else {
                @Suppress("DEPRECATION")
                Environment.getExternalStoragePublicDirectory(relativeDir(location))
            }
            dir?.mkdirs()
            dir?.let { File(it, name).outputStream() }
        } else {
            val existing = list(context, location, "").firstOrNull { it.name == name }?.uri
            val uri = existing ?: context.contentResolver.insert(collection(location), ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir(location))
            })
            uri?.let { context.contentResolver.openOutputStream(it, "wt") }
        }
    } catch (e: Exception) {
        null
    }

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
