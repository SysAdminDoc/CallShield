package com.sysadmindoc.callshield.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.model.ExternalBlocklistImportResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** Adds a caller label list from a file the user picked. */
internal object CallerLabelFiles {
    private const val TAG = "CallerLabelFiles"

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

    suspend fun importFromUri(
        context: Context,
        repository: SpamRepository,
        uri: Uri,
    ): ExternalBlocklistImportResult {
        val file =
            withContext(Dispatchers.IO) { read(context, uri) }
                ?: return refused(context.getString(R.string.caller_label_file_unreadable))
        val bytes =
            file.bytes ?: return refused(
                context.getString(
                    R.string.caller_label_file_too_big,
                    file.name,
                    CallerLabelListParser.MAX_LABEL_LIST_MEGABYTES,
                    CallerLabelListParser.MAX_ARCHIVE_MEGABYTES,
                ),
            )
        return repository.importCallerLabelFile(file.name, bytes)
    }

    private fun refused(message: String) = ExternalBlocklistImportResult(success = false, message = message)

    private class PickedFile(
        val name: String,
        /** Null when the file is larger than even a database archive may be. */
        val bytes: ByteArray?,
    )

    /** The file's display name and bytes, or null when it can't be read at all. */
    private fun read(
        context: Context,
        uri: Uri,
    ): PickedFile? =
        try {
            context.contentResolver.openInputStream(uri)?.let { stream ->
                PickedFile(displayName(context, uri), stream.readBytesBounded(CallerLabelListParser.MAX_ARCHIVE_BYTES))
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Label list file access was lost", e)
            null
        } catch (e: IOException) {
            // Gone, moved, or a provider that failed the read.
            Log.w(TAG, "Label list file couldn't be read", e)
            null
        }

    private fun displayName(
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
