package com.sysadmindoc.callshield.data

import android.content.Context
import android.net.Uri
import android.util.Log
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Types
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.util.cleanPhoneText
import com.sysadmindoc.callshield.util.filterAsciiDigits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Feature 12: Export/import blocklist.
 * Exports user blocklist as JSON, imports from JSON file.
 */
object BlocklistExporter {
    private const val MIN_IMPORTED_DIGITS = 5

    private val moshi = JsonMoshi.shared

    data class ImportResult(
        val importedCount: Int,
        val message: String,
        val success: Boolean,
        /** Numbers on the trusted list that the file named; they stay trusted and aren't blocked. */
        val skippedTrusted: Int = 0,
    )

    @JsonClass(generateAdapter = true)
    data class ExportData(
        val version: Int = 1,
        val app: String = "CallShield",
        val exported: String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()),
        val numbers: List<ExportNumber>,
    )

    @JsonClass(generateAdapter = true)
    data class ExportNumber(
        val number: String,
        val type: String,
        val description: String,
    )

    fun exportToJson(numbers: List<SpamNumber>): String {
        val data =
            ExportData(
                numbers = numbers.map { ExportNumber(it.number, it.type, it.description) },
            )
        val adapter = moshi.adapter(ExportData::class.java).indent("  ")
        return adapter.toJson(data)
    }

    suspend fun exportAndShare(
        context: Context,
        numbers: List<SpamNumber>,
    ) {
        val chooserIntent =
            withContext(Dispatchers.IO) {
                val json = exportToJson(numbers)
                val dir = File(context.cacheDir, "exports").apply { mkdirs() }
                dir.listFiles { file -> file.name.startsWith("callshield_blocklist_") }?.forEach { it.delete() }
                val file = File(dir, "callshield_blocklist_${System.currentTimeMillis()}.json")
                file.writeText(json)

                val shareIntent =
                    FileShareIntent.forFile(
                        context = context,
                        file = file,
                        mimeType = "application/json",
                        subject = context.getString(R.string.blocklist_export_subject),
                    )
                FileShareIntent.chooser(shareIntent, context.getString(R.string.blocklist_export_chooser_title))
            }

        withContext(Dispatchers.Main) {
            context.startActivity(chooserIntent)
        }
    }

    fun parseImport(json: String): List<ExportNumber> {
        val parsed =
            parseExportEnvelope(json)
                ?: parseStructuredList(json)
                ?: parseSimpleNumberList(json)?.map { number ->
                    ExportNumber(number = number, type = "unknown", description = "")
                }
                ?: parsePlainTextNumbers(json)?.map { number ->
                    ExportNumber(number = number, type = "unknown", description = "")
                }
                ?: emptyList()

        return parsed
            .asSequence()
            .mapNotNull(::sanitizeImportEntry)
            .distinctBy { it.number }
            .take(MAX_IMPORT_ROWS)
            .toList()
    }

    suspend fun importNumbers(
        context: Context,
        json: String,
    ): ImportResult = importNumbers(context, json, SpamRepository.getInstance(context))

    internal suspend fun importNumbers(
        context: Context,
        json: String,
        repo: SpamRepository,
    ): ImportResult {
        val numbers = parseImport(json)
        if (numbers.isEmpty()) {
            return ImportResult(
                importedCount = 0,
                message = context.getString(R.string.blocklist_import_no_valid_numbers),
                success = false,
            )
        }

        // Chunked transactions instead of one giant one: SQLite is
        // single-writer, so a 100k-row import inside one transaction holds
        // the write lock for its whole duration — and the call-screening
        // path's pre-response pending-log insert would stall behind it,
        // blowing the 5-second deadline (call rings through). Chunks bound
        // that stall to one chunk. A mid-import failure leaves earlier
        // chunks committed, which is safe: blockNumber dedupes by number, so
        // a retry converges instead of duplicating. Expired-decision cleanup
        // runs once up front instead of ~5 statements per row.
        var count = 0
        var skipped = 0
        repo.cleanupExpiredTemporaryDecisions()
        for (chunk in numbers.chunked(IMPORT_TRANSACTION_CHUNK)) {
            val result =
                repo.blockNumbersChunk(
                    chunk.map { LocalBlocklistEntry(number = it.number, type = it.type, description = it.description) },
                )
            count += result.blocked
            skipped += result.skippedTrusted
        }
        return importedResult(context, count, skipped)
    }

    private fun importedResult(
        context: Context,
        count: Int,
        skippedTrusted: Int,
    ): ImportResult {
        val imported = context.resources.getQuantityString(R.plurals.blocklist_imported_numbers, count, count)
        val message =
            if (skippedTrusted == 0) {
                imported
            } else {
                val skipped =
                    context.resources.getQuantityString(R.plurals.blocklist_import_skipped_trusted, skippedTrusted, skippedTrusted)
                context.getString(R.string.blocklist_import_result_with_skipped, imported, skipped)
            }
        return ImportResult(importedCount = count, message = message, success = true, skippedTrusted = skippedTrusted)
    }

    suspend fun importFromUri(
        context: Context,
        uri: Uri,
    ): ImportResult =
        withContext(Dispatchers.IO) {
            val copy = File.createTempFile("blocklist-import-", ".tmp", context.cacheDir)
            try {
                val stream =
                    context.contentResolver.openInputStream(uri)
                        ?: return@withContext ImportResult(
                            importedCount = 0,
                            message = context.getString(R.string.blocklist_import_could_not_open),
                            success = false,
                        )
                stream.copyToFileBounded(copy, ExternalBlocklistParser.MAX_LOCAL_IMPORT_BYTES)
                importLocalFile(context, SpamRepository.getInstance(context), copy)
            } catch (_: SecurityException) {
                ImportResult(
                    importedCount = 0,
                    message = context.getString(R.string.blocklist_import_could_not_access),
                    success = false,
                )
            } catch (e: ExternalBlocklistValidationException) {
                Log.w("BlocklistExporter", "Blocklist import refused (${e.reason})", e)
                validationFailureResult(context, e)
            } catch (e: Exception) {
                // Log the raw cause; show a localized generic reason rather than
                // leaking exception text (content URIs, parser internals) to the UI.
                Log.w("BlocklistExporter", "Blocklist import failed", e)
                ImportResult(
                    importedCount = 0,
                    message =
                        context.getString(
                            R.string.blocklist_import_failed,
                            context.getString(R.string.blocklist_import_fallback_read_error),
                        ),
                    success = false,
                )
            } finally {
                copy.delete()
            }
        }

    /**
     * Imports a local JSON, CSV, or TXT blocklist [file] into [repo]. JSON uses
     * the existing Moshi parser; CSV and TXT stream line-by-line up to
     * [ExternalBlocklistParser.MAX_LOCAL_IMPORT_ROWS] / [ExternalBlocklistParser.MAX_LOCAL_IMPORT_BYTES]
     * in chunked Room transactions with full validation before any write.
     */
    internal suspend fun importLocalFile(
        context: Context,
        repo: SpamRepository,
        file: File,
        maxRows: Int = ExternalBlocklistParser.MAX_LOCAL_IMPORT_ROWS,
    ): ImportResult =
        try {
            val leading = firstNonWhitespaceChar(file)
            when {
                leading == null -> {
                    ImportResult(
                        importedCount = 0,
                        message = context.getString(R.string.blocklist_import_empty),
                        success = false,
                    )
                }

                leading == '{' || leading == '[' -> {
                    val json =
                        file.inputStream().readTextBounded(ExternalBlocklistParser.MAX_LOCAL_IMPORT_BYTES)
                            ?: return ImportResult(
                                importedCount = 0,
                                message = context.getString(R.string.blocklist_import_fallback_read_error),
                                success = false,
                            )
                    importNumbers(context, json, repo)
                }

                else -> {
                    var count = 0
                    var skipped = 0
                    var cleanupDone = false
                    ExternalBlocklistParser.streamLocalCsvOrTextFile(
                        file = file,
                        maxBytes = ExternalBlocklistParser.MAX_LOCAL_IMPORT_BYTES,
                        maxRows = maxRows,
                        chunkSize = IMPORT_TRANSACTION_CHUNK,
                        normalizeNumber = { normalizeImportedNumber(it).orEmpty() },
                    ) { chunk ->
                        if (!cleanupDone) {
                            repo.cleanupExpiredTemporaryDecisions()
                            cleanupDone = true
                        }
                        val result = repo.blockNumbersChunk(chunk)
                        count += result.blocked
                        skipped += result.skippedTrusted
                    }
                    if (count == 0 && skipped == 0) {
                        ImportResult(
                            importedCount = 0,
                            message = context.getString(R.string.blocklist_import_no_valid_numbers),
                            success = false,
                        )
                    } else {
                        importedResult(context, count, skipped)
                    }
                }
            }
        } catch (e: ExternalBlocklistValidationException) {
            Log.w("BlocklistExporter", "Local blocklist import refused (${e.reason})", e)
            validationFailureResult(context, e)
        }

    private fun firstNonWhitespaceChar(file: File): Char? {
        file.inputStream().bufferedReader(Charsets.UTF_8).use { reader ->
            var first = true
            while (true) {
                val ch = reader.read()
                if (ch < 0) return null
                val c = ch.toChar()
                if (first && c == '\uFEFF') {
                    first = false
                    continue
                }
                first = false
                if (!c.isWhitespace()) return c
            }
        }
    }

    private fun validationFailureResult(
        context: Context,
        e: ExternalBlocklistValidationException,
    ): ImportResult {
        val message =
            if (e.reason == ExternalBlocklistFailureReason.EMPTY) {
                context.getString(R.string.blocklist_import_no_valid_numbers)
            } else {
                context.getString(
                    R.string.blocklist_import_failed,
                    context.getString(R.string.blocklist_import_fallback_read_error),
                )
            }
        return ImportResult(importedCount = 0, message = message, success = false)
    }

    private fun parseExportEnvelope(json: String): List<ExportNumber>? =
        try {
            val adapter = moshi.adapter(ExportData::class.java)
            adapter.fromJson(json)?.numbers
        } catch (_: Exception) {
            null
        }

    private fun parseStructuredList(json: String): List<ExportNumber>? =
        try {
            val type = Types.newParameterizedType(List::class.java, ExportNumber::class.java)
            val adapter = moshi.adapter<List<ExportNumber>>(type)
            adapter.fromJson(json)
        } catch (_: Exception) {
            null
        }

    private fun parseSimpleNumberList(json: String): List<String>? =
        try {
            val type = Types.newParameterizedType(List::class.java, String::class.java)
            val adapter = moshi.adapter<List<String>>(type)
            adapter.fromJson(json)
        } catch (_: Exception) {
            null
        }

    private fun parsePlainTextNumbers(json: String): List<String>? {
        val lines =
            json
                .lineSequence()
                .map { it.substringBefore('#').trim().trim(',') }
                .filter { it.isNotBlank() }
                .toList()

        return lines.takeIf { it.isNotEmpty() }
    }

    private fun sanitizeImportEntry(entry: ExportNumber): ExportNumber? {
        val normalizedNumber = normalizeImportedNumber(entry.number) ?: return null
        return ExportNumber(
            number = normalizedNumber,
            type = entry.type.trim().ifBlank { "unknown" },
            description = entry.description.trim(),
        )
    }

    private fun normalizeImportedNumber(rawNumber: String): String? {
        // A tel: link, invisible marks or fullwidth digits would otherwise cost the number its "+".
        val trimmed = cleanPhoneText(rawNumber).trim()
        val digits = filterAsciiDigits(trimmed)
        if (digits.length !in MIN_IMPORTED_DIGITS..15) {
            return null
        }
        return if (trimmed.startsWith("+")) "+$digits" else digits
    }
}
