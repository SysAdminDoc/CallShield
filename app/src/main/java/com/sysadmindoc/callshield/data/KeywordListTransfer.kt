package com.sysadmindoc.callshield.data

import android.content.Context
import android.content.res.Resources
import android.net.Uri
import android.util.Log
import com.squareup.moshi.JsonWriter
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.KeywordListParser.FileKind
import com.sysadmindoc.callshield.data.model.SmsKeywordRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Buffer
import java.io.File
import java.io.IOException

/** The message to show after an import, and the rules it added, which is what Undo takes out. */
data class KeywordImportOutcome(
    val message: String,
    val addedIds: List<Long> = emptyList(),
)

/**
 * Moves SMS keywords in and out of the app as CSV, JSON or plain text, so
 * people can keep a list outside the phone and share it. [KeywordListParser]
 * reads the files; the three formats are described there.
 *
 * A file carries the keyword, its description, and whether case and accents
 * count (TXT only the keyword). Switched-off rules and schedules travel in a
 * backup instead.
 */
object KeywordListTransfer {
    const val FORMAT_CSV = "csv"
    const val FORMAT_JSON = "json"
    const val FORMAT_TXT = "txt"

    private const val TAG = "KeywordListTransfer"
    private const val EXPORT_PREFIX = "callshield_keywords_"
    private const val JSON_FORMAT_NAME = "callshield-keywords"
    private const val JSON_VERSION = 1

    /** Room for the longest list many times over, and little enough to read whole. */
    private const val MAX_FILE_BYTES = 4L * 1024L * 1024L

    /** A spreadsheet reads a cell starting with one of these as a formula. */
    private const val FORMULA_TRIGGERS = "=+-@\t\r"

    /** What the import picker offers, the same as for trusted lists. */
    val importMimeTypes: Array<String> get() = TrustedListTransfer.importMimeTypes

    internal fun toCsv(rules: List<SmsKeywordRule>): String =
        buildString {
            append("keyword,description,case_sensitive,ignore_accents\n")
            rules.forEach { rule ->
                append(csvCell(rule.keyword)).append(',')
                append(csvCell(rule.description)).append(',')
                append(rule.caseSensitive).append(',')
                append(rule.ignoreAccents).append('\n')
            }
        }

    internal fun toJson(rules: List<SmsKeywordRule>): String {
        val buffer = Buffer()
        JsonWriter.of(buffer).use { writer ->
            writer.indent = "  "
            writer.beginObject()
            writer.name("format").value(JSON_FORMAT_NAME)
            writer.name("version").value(JSON_VERSION.toLong())
            writer.name("entries").beginArray()
            rules.forEach { rule ->
                writer.beginObject()
                writer.name("keyword").value(rule.keyword)
                writer.name("description").value(rule.description)
                writer.name("case_sensitive").value(rule.caseSensitive)
                writer.name("ignore_accents").value(rule.ignoreAccents)
                writer.endObject()
            }
            writer.endArray()
            writer.endObject()
        }
        return buffer.readUtf8()
    }

    /** One keyword per line. A `#` at the start would make it a comment, so it gets a `\` before it. */
    internal fun toTxt(rules: List<SmsKeywordRule>): String =
        buildString {
            rules.forEach { rule ->
                val line = flat(rule.keyword)
                if (line.startsWith('#') || KeywordListParser.isEscapedHash(line)) append('\\')
                append(line).append('\n')
            }
        }

    /** Writes [rules] as [format] to a cache file and opens the share sheet. */
    suspend fun exportAndShare(
        context: Context,
        rules: List<SmsKeywordRule>,
        format: String,
    ) {
        val chooser =
            withContext(Dispatchers.IO) {
                val (text, mimeType) =
                    when (format) {
                        FORMAT_JSON -> toJson(rules) to "application/json"

                        FORMAT_TXT -> toTxt(rules) to "text/plain"

                        // Excel reads a CSV as UTF-8 only when it starts with the byte order mark.
                        else -> Char(0xFEFF) + toCsv(rules) to "text/csv"
                    }
                val dir = File(context.cacheDir, "exports").apply { mkdirs() }
                dir.listFiles { file -> file.name.startsWith(EXPORT_PREFIX) }?.forEach { it.delete() }
                val file = File(dir, "$EXPORT_PREFIX${System.currentTimeMillis()}.$format")
                file.writeText(text)
                val share = FileShareIntent.forFile(context, file, mimeType, context.getString(R.string.keyword_export_subject))
                FileShareIntent.chooser(share, context.getString(R.string.keyword_export_chooser_title))
            }
        withContext(Dispatchers.Main) { context.startActivity(chooser) }
    }

    /** Reads a picked file and adds the keywords the list doesn't have. */
    suspend fun importFromUri(
        context: Context,
        repository: SpamRepository,
        uri: Uri,
    ): KeywordImportOutcome =
        withContext(Dispatchers.IO) {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.readBytesBounded(MAX_FILE_BYTES)
                if (bytes == null) {
                    refused(context, R.string.trusted_import_could_not_read)
                } else {
                    add(context, repository, KeywordListParser.parse(KeywordListParser.decode(bytes), kindOf(context, uri)))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: KeywordListTooLongException) {
                Log.w(TAG, "Keyword import refused", e)
                refused(context, R.string.keyword_import_too_many)
            } catch (e: SecurityException) {
                Log.w(TAG, "Keyword import lost access", e)
                refused(context, R.string.trusted_import_could_not_read)
            } catch (e: IOException) {
                // Gone, moved, or a provider that failed the read.
                Log.w(TAG, "Keyword import couldn't read the file", e)
                refused(context, R.string.trusted_import_could_not_read)
            } catch (e: KeywordListFormatException) {
                Log.w(TAG, "Keyword import refused", e)
                refused(context, R.string.keyword_import_unreadable)
            } catch (e: Exception) {
                Log.w(TAG, "Keyword import failed", e)
                refused(context, R.string.action_failed)
            }
        }

    private suspend fun add(
        context: Context,
        repository: SpamRepository,
        parsed: KeywordTransferParse,
    ): KeywordImportOutcome {
        if (parsed.entries.isEmpty()) return refused(context, R.string.keyword_import_empty)
        val addedIds = repository.importKeywordRules(parsed.entries)
        val already = parsed.entries.size - addedIds.size + parsed.repeated
        return KeywordImportOutcome(summary(context.resources, addedIds.size, already, parsed.skipped), addedIds)
    }

    private fun refused(
        context: Context,
        message: Int,
    ) = KeywordImportOutcome(context.getString(message))

    /** "Added 12 keywords, 3 already in your list, 1 row skipped". */
    private fun summary(
        resources: Resources,
        added: Int,
        already: Int,
        skipped: Int,
    ): String =
        listOfNotNull(
            if (added > 0) resources.getQuantityString(R.plurals.keyword_import_added, added, added) else resources.getString(R.string.keyword_import_nothing_new),
            already.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.keyword_import_already, it, it) },
            skipped.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.keyword_import_skipped, it, it) },
        ).reduce { text, next -> resources.getString(R.string.blocklist_import_result_with_skipped, text, next) }

    /** What the file's name says it is, or its type when the name has no ending this knows. */
    private fun kindOf(
        context: Context,
        uri: Uri,
    ): FileKind? {
        val type = context.contentResolver.getType(uri).orEmpty()
        return when (CallerLabelFiles.displayName(context, uri).substringAfterLast('.', "").lowercase()) {
            FORMAT_TXT -> FileKind.TXT
            FORMAT_CSV -> FileKind.CSV
            FORMAT_JSON -> FileKind.JSON
            else -> FileKind.CSV.takeIf { type == "text/csv" || type == "text/comma-separated-values" }
        }
    }

    /**
     * A leading apostrophe keeps a spreadsheet from running a cell that reads
     * as a formula, and [unguard] takes it off again on import. A cell that
     * already looks guarded gets one more, so it comes back as it was.
     */
    private fun csvCell(value: String): String {
        val cell = flat(if (isFormula(value)) "'$value" else value)
        val quoted = cell.any { it == ',' || it == ';' || it == '"' || it == '\t' } || cell.startsWith('#') || cell != cell.trim()
        return if (quoted) "\"${cell.replace("\"", "\"\"")}\"" else cell
    }

    internal fun unguard(cell: String): String = if (cell.startsWith('\'') && isFormula(cell)) cell.substring(1) else cell

    private fun isFormula(cell: String): Boolean = cell.trimStart('\'').firstOrNull()?.let { it in FORMULA_TRIGGERS } ?: false

    private fun flat(value: String): String = value.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ')
}
