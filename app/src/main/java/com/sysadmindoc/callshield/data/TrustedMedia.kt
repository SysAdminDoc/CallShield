package com.sysadmindoc.callshield.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.UUID

/**
 * A trusted person's private photo and ring sound (#60), kept in the app's own
 * files: never in the system contacts, the gallery or the media store, and
 * left out of Android's cloud backup, phone-to-phone transfer and CallShield's
 * backup file (res/xml/backup_rules.xml and data_extraction_rules.xml include
 * only the settings). Each file has a random name; the entry's row names it.
 *
 * A photo is decoded, turned upright, scaled to [MAX_PHOTO_PX] on its long
 * side and written again as a JPEG, which leaves its metadata (place, camera,
 * time) behind. A ring sound is copied as it is, up to [MAX_RING_BYTES]; how
 * long it plays is capped where it plays. Senior care's own attention sounds
 * (#53) are kept here as ring sounds too, named by the settings instead of an
 * entry. Everything here reads and writes files: call it off the main thread.
 */
object TrustedMedia {
    private const val TAG = "TrustedMedia"
    private const val DIR = "trusted_media"
    private const val CAMERA_DIR = "camera"
    private const val PHOTO_PREFIX = "photo-"
    private const val RING_PREFIX = "ring-"
    private const val PART_SUFFIX = ".part"
    private const val DEFAULT_RING_EXTENSION = "m4a"
    private const val JPEG_QUALITY = 85
    private const val COPY_BUFFER = 16 * 1024

    /** A photo's long side, in pixels, once it's stored. */
    const val MAX_PHOTO_PX = 512

    /** The biggest ring sound file kept, about 5 MB. */
    const val MAX_RING_BYTES = 5L * 1024 * 1024

    /** A file written this recently may be one an editor is about to name, so a sweep leaves it. */
    internal const val SWEEP_GRACE_MS = 60_000L

    private val storedName = Regex("^(?:photo|ring)-[0-9a-f-]{36}\\.[a-z0-9]{1,5}$")
    private val extension = Regex("^[a-z0-9]{1,5}$")

    /** Why an import didn't keep the file. */
    enum class Failure {
        /** Over the size cap. */
        TOO_BIG,

        /** Couldn't be opened or read as what it should be. */
        UNREADABLE,
    }

    class ImportException(
        val failure: Failure,
        cause: Throwable? = null,
    ) : IOException(failure.name, cause)

    fun directory(context: Context): File = File(context.filesDir, DIR)

    /** The stored file [name] names, or null when the name isn't one of ours or the file is gone or unreadable. */
    fun file(
        context: Context,
        name: String?,
    ): File? {
        if (name.isNullOrEmpty() || !storedName.matches(name)) return null
        return File(directory(context), name).takeIf { it.isFile && it.canRead() }
    }

    /** Whether [name] is a ring sound's file name rather than a photo's. */
    fun isRing(name: String): Boolean = name.startsWith(RING_PREFIX)

    /** The ring sound file's type, for a copy saved elsewhere. */
    fun ringExtension(name: String): String = name.substringAfterLast('.', DEFAULT_RING_EXTENSION)

    /**
     * Stores the image at [uri] as a photo and returns its file name. Throws
     * [ImportException] when it can't be read as an image.
     */
    fun importPhoto(
        context: Context,
        uri: Uri,
    ): String {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(context, uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) failImport(Failure.UNREADABLE)
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight) }
        val decoded =
            open(context, uri).use { BitmapFactory.decodeStream(it, null, options) }
                ?: failImport(Failure.UNREADABLE)
        val orientation =
            try {
                resolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
            } catch (e: IOException) {
                Log.w(TAG, "No orientation in the photo", e)
                null
            } ?: ExifInterface.ORIENTATION_NORMAL
        val upright = scaledUpright(decoded, orientation)
        val name = PHOTO_PREFIX + UUID.randomUUID() + ".jpg"
        write(context, name) { out ->
            if (!upright.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) failImport(Failure.UNREADABLE)
        }
        if (upright !== decoded) upright.recycle()
        decoded.recycle()
        return name
    }

    /**
     * Copies the sound at [uri] as a ring sound and returns its file name.
     * Throws [ImportException] when it's over [MAX_RING_BYTES] or can't be read.
     */
    fun importRing(
        context: Context,
        uri: Uri,
    ): String {
        val (displayName, size) = describe(context, uri)
        if (size != null && size > MAX_RING_BYTES) failImport(Failure.TOO_BIG)
        val name = RING_PREFIX + UUID.randomUUID() + "." + ringExtensionFor(context, uri, displayName)
        open(context, uri).use { input ->
            write(context, name) { out ->
                val buffer = ByteArray(COPY_BUFFER)
                var copied = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    copied += read
                    // A provider that didn't say the size, or said it wrong, is held to the cap here.
                    if (copied > MAX_RING_BYTES) failImport(Failure.TOO_BIG)
                    out.write(buffer, 0, read)
                }
                if (copied == 0L) failImport(Failure.UNREADABLE)
            }
        }
        return name
    }

    /** What the picked file at [uri] is called, without its extension, or null when its app doesn't say. */
    fun titleOf(
        context: Context,
        uri: Uri,
    ): String? =
        describe(context, uri)
            .first
            ?.substringBeforeLast('.')
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    /** Writes a copy of the ring sound [name] to [target], a document the user picked. False when it couldn't. */
    fun copyTo(
        context: Context,
        name: String,
        target: Uri,
    ): Boolean {
        val source = file(context, name) ?: return false
        return try {
            context.contentResolver.openOutputStream(target, "w")?.use { out -> source.inputStream().use { it.copyTo(out) } } != null
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't save a copy of the ring sound", e)
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "Couldn't save a copy of the ring sound", e)
            false
        }
    }

    /** The stored photo [name], decoded for a screen, or null. */
    fun loadPhoto(
        context: Context,
        name: String?,
    ): Bitmap? {
        val photo = file(context, name) ?: return null
        return try {
            BitmapFactory.decodeFile(photo.path)
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "Couldn't decode a photo", e)
            null
        }
    }

    /**
     * A new empty file in the cache for the camera app to write a photo to
     * (res/xml/file_paths.xml shares the folder). The photo is imported from
     * it and the file deleted; anything older left there goes now.
     */
    fun newCameraFile(context: Context): File {
        val dir = File(context.cacheDir, CAMERA_DIR)
        if (!dir.mkdirs() && !dir.isDirectory) throw IOException("No camera folder")
        dir.listFiles()?.forEach { old -> if (old.isFile) old.delete() }
        return File(dir, "shot-" + UUID.randomUUID() + ".jpg")
    }

    /** Deletes the stored file [name]; a name that isn't ours is left alone. */
    fun delete(
        context: Context,
        name: String?,
    ) {
        if (name.isNullOrEmpty() || !storedName.matches(name)) return
        val stored = File(directory(context), name)
        if (stored.exists() && !stored.delete()) Log.w(TAG, "Couldn't delete a trusted media file")
    }

    /**
     * Deletes every stored file not in [keep], plus any import left half
     * written, except files changed in the last [SWEEP_GRACE_MS] before [now].
     * Returns how many went.
     */
    fun deleteAllExcept(
        context: Context,
        keep: Set<String>,
        now: Long = System.currentTimeMillis(),
    ): Int {
        val files = directory(context).listFiles() ?: return 0
        return files.count { stored ->
            stored.isFile &&
                stored.name !in keep &&
                stored.lastModified() <= now - SWEEP_GRACE_MS &&
                stored.delete()
        }
    }

    private fun failImport(
        failure: Failure,
        cause: Throwable? = null,
    ): Nothing = throw ImportException(failure, cause)

    private fun open(
        context: Context,
        uri: Uri,
    ): InputStream =
        try {
            context.contentResolver.openInputStream(uri) ?: failImport(Failure.UNREADABLE)
        } catch (e: ImportException) {
            throw e
        } catch (e: IOException) {
            failImport(Failure.UNREADABLE, e)
        } catch (e: SecurityException) {
            failImport(Failure.UNREADABLE, e)
        } catch (e: IllegalArgumentException) {
            failImport(Failure.UNREADABLE, e)
        }

    /** Writes [name] through a part file, so a failed or cut-off import leaves no file an entry could name. */
    private fun write(
        context: Context,
        name: String,
        body: (java.io.OutputStream) -> Unit,
    ) {
        val dir = directory(context)
        if (!dir.mkdirs() && !dir.isDirectory) failImport(Failure.UNREADABLE)
        val part = File(dir, name + PART_SUFFIX)
        try {
            part.outputStream().use(body)
            if (!part.renameTo(File(dir, name))) failImport(Failure.UNREADABLE)
        } catch (e: ImportException) {
            part.delete()
            throw e
        } catch (e: IOException) {
            part.delete()
            failImport(Failure.UNREADABLE, e)
        }
    }

    private fun describe(
        context: Context,
        uri: Uri,
    ): Pair<String?, Long?> =
        try {
            context.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val displayName = if (nameColumn >= 0 && !cursor.isNull(nameColumn)) cursor.getString(nameColumn) else null
                    val size = if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) cursor.getLong(sizeColumn) else null
                    displayName to size
                }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't read the sound's name and size", e)
            null
        } ?: (null to null)

    private fun ringExtensionFor(
        context: Context,
        uri: Uri,
        displayName: String?,
    ): String {
        val fromName =
            displayName
                ?.substringAfterLast('.', "")
                ?.lowercase(Locale.ROOT)
                ?.takeIf { extension.matches(it) }
        if (fromName != null) return fromName
        val type =
            try {
                context.contentResolver.getType(uri)
            } catch (_: RuntimeException) {
                null
            }
        return type
            ?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
            ?.lowercase(Locale.ROOT)
            ?.takeIf { extension.matches(it) }
            ?: DEFAULT_RING_EXTENSION
    }

    /** The power-of-two step that keeps the decoded image at least twice [MAX_PHOTO_PX] on its long side. */
    private fun sampleSize(
        width: Int,
        height: Int,
    ): Int {
        var sample = 1
        val longSide = maxOf(width, height)
        while (longSide / (sample * 2) >= MAX_PHOTO_PX * 2) sample *= 2
        return sample
    }

    private fun scaledUpright(
        bitmap: Bitmap,
        orientation: Int,
    ): Bitmap {
        val longSide = maxOf(bitmap.width, bitmap.height)
        val scale = if (longSide > MAX_PHOTO_PX) MAX_PHOTO_PX.toFloat() / longSide else 1f
        val matrix =
            Matrix().apply {
                postScale(scale, scale)
                when (orientation) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(ROTATE_90)
                    ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(ROTATE_180)
                    ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(ROTATE_270)
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
                    ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
                }
            }
        if (matrix.isIdentity) return bitmap
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private const val ROTATE_90 = 90f
    private const val ROTATE_180 = 180f
    private const val ROTATE_270 = 270f
}
