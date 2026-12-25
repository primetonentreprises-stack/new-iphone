package app.prosensor.camera

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import java.io.IOException
import java.io.OutputStream

/** Saves photos to the phone's shared gallery. Nothing ever leaves the phone. */
class PhotoStore(context: Context) {
    private val resolver = context.applicationContext.contentResolver
    private val volume = context.getExternalFilesDir(null) ?: context.filesDir

    /**
     * The file stays hidden from other apps until it is complete, and is removed if writing fails,
     * so a half-written photo never appears in the gallery.
     */
    fun save(fileName: String, mime: String, takenAtMs: Long, write: (OutputStream) -> Unit): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
            put(MediaStore.MediaColumns.DATE_TAKEN, takenAtMs)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(COLLECTION, values) ?: throw IOException("Could not create a file in the gallery")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("Could not open the new file")).use(write)
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            try { resolver.delete(uri, null, null) } catch (d: Exception) { Log.w(TAG, "Could not remove $uri", d) }
            throw e
        }
    }

    /** The newest photo this app took. Android shows an app its own photos without any permission. */
    fun latest(includeRaw: Boolean): Uri? = try {
        resolver.query(
            COLLECTION, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.MIME_TYPE} != ?",
            arrayOf("$FOLDER%", if (includeRaw) "" else MIME_DNG), "${MediaStore.MediaColumns.DATE_ADDED} DESC",
        )?.use { if (it.moveToFirst()) ContentUris.withAppendedId(COLLECTION, it.getLong(0)) else null }
    } catch (e: Exception) {
        Log.w(TAG, "Could not look up the latest photo", e)
        null
    }

    fun thumbnail(uri: Uri, sidePx: Int): Bitmap? = try {
        resolver.loadThumbnail(uri, Size(sidePx, sidePx), null)
    } catch (e: IOException) { null }

    fun freeBytes(): Long = try { StatFs(volume.path).availableBytes } catch (e: IllegalArgumentException) { 0L }

    companion object {
        const val MIME_JPEG = "image/jpeg"
        const val MIME_HEIC = "image/heic"
        const val MIME_DNG = "image/x-adobe-dng"
        private const val TAG = "PhotoStore"
        private val FOLDER = "${Environment.DIRECTORY_DCIM}/ProSensor"
        private val COLLECTION: Uri = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    }
}
