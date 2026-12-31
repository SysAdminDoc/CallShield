package com.sysadmindoc.callshield.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.model.ExternalBlocklistImportResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Adds a caller label list from a file the user picked. */
internal object CallerLabelFiles {
    private const val TAG = "CallerLabelFiles"

    /** The picked file's copy in the cache folder, deleted once it's read. */
    private const val COPY_PREFIX = "picked-label-list-"

    /** What the file picker offers: CSV or JSON, often typed loosely, or a YACB database zip. */
    val importMimeTypes =
        arrayOf(
            "text/csv",
            "text/comma-separated-values",
            "application/json",
            "text/plain",
            "application/octet-stream",
            "application/zip",
            "application/x-zip-compressed",
        )

    /**
     * Copies the picked file to the cache folder a buffer at a time and reads
     * it from there, so a YACB database up to the archive cap never has to fit
     * in memory. The copy is deleted whatever happens.
     */
    suspend fun importFromUri(
        context: Context,
        repository: SpamRepository,
        uri: Uri,
    ): ExternalBlocklistImportResult {
        val name = withContext(Dispatchers.IO) { displayName(context, uri) }
        val copy = withContext(Dispatchers.IO) { File.createTempFile(COPY_PREFIX, ".tmp", context.cacheDir) }
        try {
            when (withContext(Dispatchers.IO) { copy(context, uri, copy) }) {
                Copied.OK -> Unit
                Copied.UNREADABLE -> return refused(context.getString(R.string.caller_label_file_unreadable))
                Copied.TOO_BIG -> return refused(tooBig(context, name))
                Copied.NO_SPACE -> return refused(context.getString(R.string.external_list_failed_no_space))
            }
            return repository.importCallerLabelFile(name, copy)
        } finally {
            copy.delete()
        }
    }

    private fun tooBig(
        context: Context,
        name: String,
    ) = context.getString(
        R.string.caller_label_file_too_big,
        name,
        CallerLabelListParser.MAX_LABEL_LIST_MEGABYTES,
        CallerLabelListParser.MAX_ARCHIVE_MEGABYTES,
    )

    private fun refused(message: String) = ExternalBlocklistImportResult(success = false, message = message)

    private enum class Copied { OK, UNREADABLE, TOO_BIG, NO_SPACE }

    private fun copy(
        context: Context,
        uri: Uri,
        target: File,
    ): Copied =
        try {
            val stream = context.contentResolver.openInputStream(uri)
            if (stream == null) {
                Copied.UNREADABLE
            } else {
                stream.copyToFileBounded(target, CallerLabelListParser.MAX_ARCHIVE_BYTES, declaredSize(context, uri))
                Copied.OK
            }
        } catch (e: ExternalBlocklistValidationException) {
            Log.w(TAG, "Label list file is over the cap", e)
            Copied.TOO_BIG
        } catch (e: ListStorageFullException) {
            Log.w(TAG, "No room to copy the label list file", e)
            Copied.NO_SPACE
        } catch (e: SecurityException) {
            Log.w(TAG, "Label list file access was lost", e)
            Copied.UNREADABLE
        } catch (e: IOException) {
            // Gone, moved, or a provider that failed the read.
            Log.w(TAG, "Label list file couldn't be read", e)
            Copied.UNREADABLE
        }

    /** The size the file's provider reports, or -1 when it doesn't say. */
    private fun declaredSize(
        context: Context,
        uri: Uri,
    ): Long =
        try {
            context.contentResolver
                .query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1L }
                ?: -1L
        } catch (e: SecurityException) {
            Log.w(TAG, "Label list file size unavailable", e)
            -1L
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Label list file size unavailable", e)
            -1L
        }

    internal fun displayName(
        context: Context,
        uri: Uri,
    ): String {
        val name =
            try {
                context.contentResolver
                    .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            } catch (e: SecurityException) {
                Log.w(TAG, "Label list file name unavailable", e)
                null
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Label list file name unavailable", e)
                null
            }
        return name ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')
    }
}
