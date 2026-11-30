package com.sysadmindoc.callshield.data

import android.content.Context
import android.net.Uri
import android.util.Log
import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Buffer
import java.io.File
import java.io.IOException

/** One trusted caller in an import or export file. */
data class TrustedTransferEntry(
    val number: String,
    val name: String = "",
    val note: String = "",
)

/** What a trusted-list file held: its rows, and how many rows had no number. */
internal data class TrustedTransferParse(
    val entries: List<TrustedTransferEntry>,
    val skippedRows: Int,
)

/** A file that isn't a trusted list this app can read. */
internal class TrustedTransferFormatException(
    message: String,
) : IllegalArgumentException(message)

/**
 * Moves trusted callers and their private names in and out of the app.
 *
 * CSV is `number,name,note` with an optional header row; a file without a
 * header reads its columns in that order. JSON is an object with an
 * `entries` array (what [toJson] writes) or a bare array, each item an
 * object with `number`, `name` and `note`. Both are read with a size and
 * row cap, the same ones the blocklist import uses.
 */
@Suppress("TooManyFunctions")
object TrustedListTransfer {
    const val FORMAT_CSV = "csv"
    const val FORMAT_JSON = "json"

    private const val TAG = "TrustedListTransfer"
    private const val JSON_FORMAT_NAME = "callshield-trusted"
    private const val JSON_VERSION = 1
    private const val MAX_NOTE_LENGTH = 200
    private val BYTE_ORDER_MARK = Char(0xFEFF).toString()

    private val numberFields = setOf("number", "phone", "phone_number", "phonenumber", "msisdn", "numero")
    private val nameFields = setOf("name", "alias", "label", "nombre")
    private val noteFields = setOf("note", "notes", "description", "comment", "desc")
    private val formulaTriggers = charArrayOf('=', '+', '-', '@', '\t', '\r')

    /** Mime types the import picker offers; providers report CSV under several. */
    val importMimeTypes =
        arrayOf("text/csv", "text/comma-separated-values", "application/json", "text/plain", "application/octet-stream")

    /** Reads [text] as JSON when it starts like JSON, otherwise as CSV. */
    internal fun parse(text: String): TrustedTransferParse {
        val body = text.removePrefix(BYTE_ORDER_MARK)
        val trimmed = body.trimStart()
        val rows = if (trimmed.startsWith("{") || trimmed.startsWith("[")) parseJson(body) else parseCsv(body)
        val entries = rows.filter { it.number.isNotBlank() }
        return TrustedTransferParse(
            entries = entries.map { it.copy(name = CallerDisplayName.sanitize(it.name), note = cleanNote(it.note)) },
            skippedRows = rows.size - entries.size,
        )
    }

    internal fun toCsv(entries: List<WhitelistEntry>): String =
        buildString {
            append("number,name,note\n")
            entries.forEach { entry ->
                append(csvCell(entry.number)).append(',')
                append(csvCell(entry.name)).append(',')
                append(csvCell(entry.description)).append('\n')
            }
        }

    internal fun toJson(entries: List<WhitelistEntry>): String {
        val buffer = Buffer()
        JsonWriter.of(buffer).use { writer ->
            writer.indent = "  "
            writer.beginObject()
            writer.name("format").value(JSON_FORMAT_NAME)
            writer.name("version").value(JSON_VERSION.toLong())
            writer.name("entries").beginArray()
            entries.forEach { entry ->
                writer.beginObject()
                writer.name("number").value(entry.number)
                writer.name("name").value(entry.name)
                writer.name("note").value(entry.description)
                writer.endObject()
            }
            writer.endArray()
            writer.endObject()
        }
        return buffer.readUtf8()
    }

    /** Writes the permanent trusted entries as [format] to a cache file and opens the share sheet. */
    suspend fun exportAndShare(
        context: Context,
        entries: List<WhitelistEntry>,
        format: String,
    ) {
        val chooser =
            withContext(Dispatchers.IO) {
                val json = format == FORMAT_JSON
                val dir = File(context.cacheDir, "exports").apply { mkdirs() }
                dir.listFiles { file -> file.name.startsWith(EXPORT_PREFIX) }?.forEach { it.delete() }
                val file = File(dir, "$EXPORT_PREFIX${System.currentTimeMillis()}.${if (json) FORMAT_JSON else FORMAT_CSV}")
                file.writeText(if (json) toJson(entries) else toCsv(entries))
                val share =
                    FileShareIntent.forFile(
                        context = context,
                        file = file,
                        mimeType = if (json) "application/json" else "text/csv",
                        subject = context.getString(R.string.trusted_export_subject),
                    )
                FileShareIntent.chooser(share, context.getString(R.string.trusted_export_chooser_title))
            }
        withContext(Dispatchers.Main) { context.startActivity(chooser) }
    }

    /** Reads a picked file and adds its callers to the trusted list. Returns the message to show. */
    suspend fun importFromUri(
        context: Context,
        repository: SpamRepository,
        uri: Uri,
    ): String =
        withContext(Dispatchers.IO) {
            try {
                val text =
                    context.contentResolver.openInputStream(uri)?.readTextBounded()
                        ?: return@withContext context.getString(R.string.trusted_import_could_not_read)
                val parsed = parse(text)
                if (parsed.entries.isEmpty()) return@withContext context.getString(R.string.trusted_import_empty)
                val counts = repository.importTrustedEntries(parsed.entries)
                val changed = counts.added + counts.updated
                context.resources.getQuantityString(R.plurals.trusted_import_result, changed, changed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: TrustedTransferFormatException) {
                Log.w(TAG, "Trusted list import refused", e)
                context.getString(R.string.trusted_import_unreadable)
            } catch (e: SecurityException) {
                Log.w(TAG, "Trusted list import lost access", e)
                context.getString(R.string.trusted_import_could_not_read)
            } catch (e: IOException) {
                // Gone, moved, or a provider that failed the read.
                Log.w(TAG, "Trusted list import couldn't read the file", e)
                context.getString(R.string.trusted_import_could_not_read)
            } catch (e: Exception) {
                Log.w(TAG, "Trusted list import failed", e)
                context.getString(R.string.trusted_import_unreadable)
            }
        }

    private const val EXPORT_PREFIX = "callshield_trusted_"

    private fun cleanNote(raw: String): String =
        raw
            .filterNot { it.isISOControl() && !it.isWhitespace() }
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(MAX_NOTE_LENGTH)

    /**
     * A spreadsheet reads a cell starting with = + - or @ as a formula, and a
     * number like +12125550101 starts with one. A leading apostrophe keeps it
     * text, and [unguard] takes it off again on import.
     */
    private fun csvCell(value: String): String {
        val guarded = if (value.isNotEmpty() && value.first() in formulaTriggers) "'$value" else value
        val flat = guarded.replace("\r", " ").replace("\n", " ")
        return if (flat.any { it == ',' || it == '"' } || flat != flat.trim()) "\"${flat.replace("\"", "\"\"")}\"" else flat
    }

    private fun unguard(cell: String): String = if (cell.length > 1 && cell[0] == '\'' && cell[1] in formulaTriggers) cell.substring(1) else cell

    private fun parseCsv(body: String): List<TrustedTransferEntry> {
        val lines =
            body
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .toList()
        if (lines.isEmpty()) return emptyList()
        val header = parseCsvLine(lines.first()).map { it.lowercase() }
        val hasHeader = header.any { it in numberFields }
        val numberIndex = if (hasHeader) header.indexOfFirst { it in numberFields } else 0
        val nameIndex = if (hasHeader) header.indexOfFirst { it in nameFields } else 1
        val noteIndex = if (hasHeader) header.indexOfFirst { it in noteFields } else 2
        val dataLines = if (hasHeader) lines.drop(1) else lines
        if (dataLines.size > MAX_IMPORT_ROWS) throw TrustedTransferFormatException("More than $MAX_IMPORT_ROWS rows")
        return dataLines.map { line ->
            val cells = parseCsvLine(line).map(::unguard)
            TrustedTransferEntry(
                number = cells.getOrNull(numberIndex).orEmpty(),
                name = cells.getOrNull(nameIndex).orEmpty(),
                note = cells.getOrNull(noteIndex).orEmpty(),
            )
        }
    }

    private fun parseCsvLine(line: String): List<String> {
        val cells = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var index = 0
        while (index < line.length) {
            val char = line[index]
            when {
                char == '"' && inQuotes && index + 1 < line.length && line[index + 1] == '"' -> {
                    current.append('"')
                    index++
                }

                char == '"' -> {
                    inQuotes = !inQuotes
                }

                char == ',' && !inQuotes -> {
                    cells += current.toString().trim()
                    current.clear()
                }

                else -> {
                    current.append(char)
                }
            }
            index++
        }
        cells += current.toString().trim()
        return cells
    }

    private fun parseJson(body: String): List<TrustedTransferEntry> =
        try {
            val reader = JsonReader.of(Buffer().writeUtf8(body))
            when (reader.peek()) {
                JsonReader.Token.BEGIN_ARRAY -> {
                    readEntries(reader)
                }

                JsonReader.Token.BEGIN_OBJECT -> {
                    var rows: List<TrustedTransferEntry>? = null
                    reader.beginObject()
                    while (reader.hasNext()) {
                        if (reader.nextName() in setOf("entries", "trusted", "numbers", "whitelist")) {
                            rows = readEntries(reader)
                        } else {
                            reader.skipValue()
                        }
                    }
                    reader.endObject()
                    rows ?: throw TrustedTransferFormatException("No entries array")
                }

                else -> {
                    throw TrustedTransferFormatException("Not a JSON object or array")
                }
            }
        } catch (e: TrustedTransferFormatException) {
            throw e
        } catch (e: Exception) {
            throw TrustedTransferFormatException("Invalid JSON: ${e.message.orEmpty()}")
        }

    private fun readEntries(reader: JsonReader): List<TrustedTransferEntry> {
        val rows = mutableListOf<TrustedTransferEntry>()
        reader.beginArray()
        while (reader.hasNext()) {
            if (rows.size >= MAX_IMPORT_ROWS) throw TrustedTransferFormatException("More than $MAX_IMPORT_ROWS rows")
            rows +=
                when (reader.peek()) {
                    JsonReader.Token.STRING, JsonReader.Token.NUMBER -> {
                        TrustedTransferEntry(number = reader.nextString())
                    }

                    JsonReader.Token.BEGIN_OBJECT -> {
                        readEntry(reader)
                    }

                    else -> {
                        reader.skipValue()
                        TrustedTransferEntry(number = "")
                    }
                }
        }
        reader.endArray()
        return rows
    }

    private fun readEntry(reader: JsonReader): TrustedTransferEntry {
        var number = ""
        var name = ""
        var note = ""
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName().lowercase()
            val value =
                when (reader.peek()) {
                    JsonReader.Token.STRING, JsonReader.Token.NUMBER -> {
                        reader.nextString()
                    }

                    else -> {
                        reader.skipValue()
                        null
                    }
                }
            when {
                value == null -> Unit
                field in numberFields -> number = value
                field in nameFields -> name = value
                field in noteFields -> note = value
            }
        }
        reader.endObject()
        return TrustedTransferEntry(number, name, note)
    }
}
