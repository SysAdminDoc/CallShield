package com.sysadmindoc.callshield.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Maximum bytes read from a user-selected import/backup file before it is
 * rejected. Generous enough for any realistic CallShield export (blocklists and
 * logs are small), while preventing a pathological multi-hundred-MB file from
 * being materialized whole into memory (OOM/ANR) at a trust boundary.
 */
internal const val MAX_IMPORT_FILE_BYTES: Long = 32L * 1024L * 1024L // 32 MB

/**
 * Maximum number of rows applied from a single user-selected blocklist import.
 * Bounds the per-row insert loop; far above any realistic personal blocklist.
 */
internal const val MAX_IMPORT_ROWS: Int = 100_000

/**
 * Rows per write transaction during bulk imports. SQLite is single-writer:
 * one giant transaction would stall the call-screening path's pre-response
 * log insert for the whole import, risking the 5-second deadline.
 */
internal const val IMPORT_TRANSACTION_CHUNK: Int = 250

/**
 * Read this stream as UTF-8 text, returning null if it exceeds [maxBytes]
 * instead of allocating an unbounded String. The stream is always closed.
 *
 * Unlike `bufferedReader().readText()`, this caps the read so a hostile or
 * accidentally huge SAF-selected file can't OOM the import/restore path.
 */
internal fun InputStream.readTextBounded(
    maxBytes: Long = MAX_IMPORT_FILE_BYTES,
): String? = readBytesBounded(maxBytes)?.toString(Charsets.UTF_8)

/** The phone hasn't room to save a list file while it's read; the copy so far is deleted. */
internal class ListStorageFullException(
    cause: Throwable? = null,
) : IOException("Not enough free space to save the list", cause)

/** Free space kept over a list file's own size, so saving one never fills the phone. */
internal const val LIST_FILE_FREE_SPACE_HEADROOM_BYTES: Long = 32L * 1024L * 1024L

/**
 * Copies this stream to [target] a buffer at a time, so memory stays flat
 * however big it is. Refused with OVERSIZE past [maxBytes], whatever
 * [declaredLength] (-1 when unknown) the source gave, and with
 * [ListStorageFullException] when the phone hasn't room for it. The stream
 * is always closed; on failure [target] is left for the caller to delete.
 */
internal fun InputStream.copyToFileBounded(
    target: File,
    maxBytes: Long,
    declaredLength: Long = -1L,
) {
    use { input ->
        if (declaredLength > maxBytes) refuseOversizeFile(maxBytes)
        val free = { target.absoluteFile.parentFile?.usableSpace ?: Long.MAX_VALUE }
        if (declaredLength > 0 && free() < declaredLength + LIST_FILE_FREE_SPACE_HEADROOM_BYTES) throw ListStorageFullException()
        FileOutputStream(target).use { output ->
            val chunk = ByteArray(COPY_CHUNK_BYTES)
            var total = 0L
            while (true) {
                val read = input.read(chunk)
                if (read < 0) break
                total += read
                if (total > maxBytes) refuseOversizeFile(maxBytes)
                writeChunkChecked(output, chunk, read, free)
            }
        }
    }
}

private fun writeChunkChecked(
    output: FileOutputStream,
    chunk: ByteArray,
    read: Int,
    freeSpace: () -> Long,
) {
    try {
        output.write(chunk, 0, read)
    } catch (e: IOException) {
        // A write that fails with the disk nearly full is the disk, not the list.
        if (freeSpace() < LIST_FILE_FREE_SPACE_HEADROOM_BYTES) throw ListStorageFullException(e)
        throw e
    }
}

private fun refuseOversizeFile(maxBytes: Long): Nothing = throw ExternalBlocklistValidationException(ExternalBlocklistFailureReason.OVERSIZE, "List file exceeded $maxBytes byte cap")

private const val COPY_CHUNK_BYTES = 64 * 1024

/** Read this stream into memory without exceeding [maxBytes]. */
internal fun InputStream.readBytesBounded(maxBytes: Long = MAX_IMPORT_FILE_BYTES): ByteArray? =
    use { stream ->
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = stream.read(chunk)
            if (read < 0) break
            total += read
            if (total > maxBytes) return null
            out.write(chunk, 0, read)
        }
        out.toByteArray()
    }
