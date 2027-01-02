package com.sysadmindoc.callshield.data

import com.squareup.moshi.JsonReader
import com.sysadmindoc.callshield.data.model.CallerLabel
import com.sysadmindoc.callshield.data.model.CallerLabelCategory
import com.sysadmindoc.callshield.data.model.ExternalBlocklistSubscription
import com.sysadmindoc.callshield.data.model.ListNumberPlan
import com.sysadmindoc.callshield.data.model.SpamNumber
import okio.Buffer
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

/** The rows a label list held, one per number, and how many rows were unusable. */
internal data class ParsedCallerLabels(
    val labels: List<CallerLabel>,
    val skippedRows: Int,
    /** "csv", "json" or "yacb", as the list was read. */
    val format: String = "csv",
    /** Numbers a YACB database had worth keeping that didn't fit under [CallerLabelListParser.MAX_LABEL_LIST_ROWS]. */
    val leftOutRows: Int = 0,
)

/**
 * Reads a caller label list: a number, a label and an optional category per
 * row. CSV takes a header naming the columns (number, label or name,
 * category or type) or, without one, reads them in that order. JSON is an
 * array of objects with those fields, or an object holding one under
 * `labels`, `entries`, `numbers` or `data`. The first row for a number wins.
 * A zip archive is read as a YACB database export ([YacbDatabaseParser]).
 */
@Suppress("ReturnCount", "TooGenericExceptionCaught")
internal object CallerLabelListParser {
    /** Label lists run larger than blocklists: a labeled directory of businesses, say. */
    const val MAX_LABEL_LIST_MEGABYTES = 8
    const val MAX_LABEL_LIST_BYTES = MAX_LABEL_LIST_MEGABYTES * 1024L * 1024L
    const val MAX_LABEL_LIST_ROWS = 100_000

    /**
     * A YACB database is read from a file as a stream, so its size doesn't
     * decide how much memory the import takes. It may be as big as
     * [YacbDatabaseParser.MAX_TOTAL_BYTES], what the parser lets an archive
     * inflate to: an archive is never much bigger than its contents, so a
     * larger one would be refused there anyway.
     */
    const val MAX_ARCHIVE_BYTES = YacbDatabaseParser.MAX_TOTAL_BYTES
    val MAX_ARCHIVE_MEGABYTES: Int = (MAX_ARCHIVE_BYTES / (1024L * 1024L)).toInt()
    const val MAX_LABEL_LENGTH = 80
    private const val ZIP_MAGIC_LENGTH = 4

    private val numberFields = setOf("number", "phone", "phone_number", "phonenumber", "msisdn", "numero", "tel")
    private val labelFields = setOf("label", "name", "description", "desc", "caller", "nombre", "comment")
    private val categoryFields = setOf("category", "type", "kind", "tipo", "categoria")
    private val arrayFields = setOf("labels", "entries", "numbers", "data")
    private val whitespace = Regex("\\s+")

    /** Zero-width non-joiner and joiner. */
    private val JOINERS = setOf(0x200C, 0x200D)
    private val SCRIPTS_WITHOUT_JOINERS =
        setOf(
            Character.UnicodeScript.LATIN,
            Character.UnicodeScript.CYRILLIC,
            Character.UnicodeScript.GREEK,
            Character.UnicodeScript.COMMON,
            Character.UnicodeScript.INHERITED,
            Character.UnicodeScript.UNKNOWN,
        )

    /**
     * Reads a downloaded or picked list: a zip archive as a YACB database,
     * anything else as CSV or JSON text. Each has its own size cap.
     */
    fun parseBytes(
        bytes: ByteArray,
        source: String,
        normalizeNumber: (String) -> String,
        preferredCallingCode: String? = null,
    ): ParsedCallerLabels {
        if (!isArchive(bytes)) {
            if (bytes.size > MAX_LABEL_LIST_BYTES) {
                throw ExternalBlocklistValidationException(ExternalBlocklistFailureReason.OVERSIZE, "Label list is too large")
            }
            return parse(bytes.toString(Charsets.UTF_8), source, normalizeNumber)
        }
        if (bytes.size > MAX_ARCHIVE_BYTES) {
            throw ExternalBlocklistValidationException(ExternalBlocklistFailureReason.OVERSIZE, "Label list archive is too large")
        }
        return parseArchive(ByteArrayInputStream(bytes), source, normalizeNumber, preferredCallingCode)
    }

    /**
     * Reads a list saved to [file], downloaded or picked. A YACB database is
     * read straight from the file, so memory never grows with its size; a
     * text list is read whole, within its own smaller cap.
     */
    fun parseFile(
        file: File,
        source: String,
        normalizeNumber: (String) -> String,
        preferredCallingCode: String? = null,
    ): ParsedCallerLabels {
        val head = ByteArray(ZIP_MAGIC_LENGTH)
        val headLength = file.inputStream().use { input -> input.readUpTo(head) }
        if (!isArchive(head.copyOf(headLength))) {
            if (file.length() > MAX_LABEL_LIST_BYTES) {
                throw ExternalBlocklistValidationException(ExternalBlocklistFailureReason.OVERSIZE, "Label list is too large")
            }
            return parse(file.readText(Charsets.UTF_8), source, normalizeNumber)
        }
        if (file.length() > MAX_ARCHIVE_BYTES) {
            throw ExternalBlocklistValidationException(ExternalBlocklistFailureReason.OVERSIZE, "Label list archive is too large")
        }
        return file.inputStream().buffered().use { input -> parseArchive(input, source, normalizeNumber, preferredCallingCode) }
    }

    private fun parseArchive(
        input: InputStream,
        source: String,
        normalizeNumber: (String) -> String,
        preferredCallingCode: String?,
    ): ParsedCallerLabels {
        val read = YacbDatabaseParser.read(input, MAX_LABEL_LIST_ROWS, preferredCallingCode = preferredCallingCode)
        return fromRows(read.rows, source, normalizeNumber).copy(format = ExternalBlocklistSubscription.FORMAT_YACB, leftOutRows = read.leftOut)
    }

    /** Fills [buffer] as far as the stream goes; returns how many bytes that was. */
    private fun InputStream.readUpTo(buffer: ByteArray): Int {
        var filled = 0
        while (filled < buffer.size) {
            val read = read(buffer, filled, buffer.size - filled)
            if (read < 0) break
            filled += read
        }
        return filled
    }

    /** A zip's local file header, or the end record an empty zip starts with. */
    fun isArchive(bytes: ByteArray): Boolean =
        bytes.size >= ZIP_MAGIC_LENGTH &&
            bytes[0] == 'P'.code.toByte() &&
            bytes[1] == 'K'.code.toByte() &&
            ((bytes[2] == 3.toByte() && bytes[3] == 4.toByte()) || (bytes[2] == 5.toByte() && bytes[3] == 6.toByte()))

    fun parse(
        body: String,
        source: String,
        normalizeNumber: (String) -> String,
    ): ParsedCallerLabels {
        if (body.length.toLong() > MAX_LABEL_LIST_BYTES) {
            throw ExternalBlocklistValidationException(ExternalBlocklistFailureReason.OVERSIZE, "Label list is too large")
        }
        val text = body.removePrefix(Char(0xFEFF).toString())
        val trimmed = text.trimStart()
        val json = trimmed.startsWith("{") || trimmed.startsWith("[")
        val rows = if (json) parseJson(text) else parseCsv(text)
        return fromRows(rows, source, normalizeNumber).copy(format = if (json) "json" else "csv")
    }

    /** Turns raw (number, label, category) rows into labels, first row per number. */
    fun fromRows(
        rows: List<Triple<String, String, String>>,
        source: String,
        normalizeNumber: (String) -> String,
    ): ParsedCallerLabels {
        val seen = HashSet<String>()
        var skipped = 0
        val labels =
            rows.mapNotNull { (rawNumber, rawLabel, rawCategory) ->
                val number = normalizeNumber(rawNumber)
                val label = cleanLabel(rawLabel)
                val category = CallerLabelCategory.fromRaw(rawCategory)
                when {
                    number.isBlank() || (label.isEmpty() && category == CallerLabelCategory.NEUTRAL) || !seen.add(number) -> {
                        skipped++
                        null
                    }

                    else -> {
                        CallerLabel(number = number, label = label, category = category, source = source)
                    }
                }
            }
        if (labels.isEmpty()) {
            throw ExternalBlocklistValidationException(ExternalBlocklistFailureReason.EMPTY, "Label list has no usable rows")
        }
        return ParsedCallerLabels(labels, skipped)
    }

    /**
     * [parsed] as the list machinery holds a subscribed list: every label, and
     * a blocking row for each number a spam-type category marks, filed under
     * the list's own source so turning it off takes both.
     */
    @Suppress("LongParameterList")
    fun asSubscribedList(
        id: String,
        name: String,
        url: String,
        format: String,
        parsed: ParsedCallerLabels,
        numberPlan: ListNumberPlan? = null,
        catalogId: String = "",
    ): ParsedExternalBlocklist {
        val source = ExternalBlocklistSubscription.sourceFor(id)
        val labels = parsed.labels.map { it.copy(source = source) }
        val blocking =
            labels
                .filter { CallerLabelCategory.blocks(it.category) }
                .map { label ->
                    SpamNumber(
                        number = label.number,
                        type = CallerLabelCategory.spamType(label.category),
                        reports = 1,
                        description = label.label.ifBlank { name },
                        source = source,
                    )
                }
        return ParsedExternalBlocklist(
            id = id,
            label = name,
            url = url,
            source = source,
            format = format,
            numbers = blocking,
            skippedRows = parsed.skippedRows,
            numberPlan = numberPlan,
            catalogId = catalogId,
            kind = ExternalBlocklistSubscription.KIND_LABELS,
            labels = labels,
            leftOutRows = parsed.leftOutRows,
        )
    }

    fun cleanLabel(raw: String): String =
        withoutHiddenCharacters(raw)
            .filterNot { it.isISOControl() && !it.isWhitespace() }
            .replace(whitespace, " ")
            .trim()
            .take(MAX_LABEL_LENGTH)
            .trim()

    /**
     * Direction marks and zero-width characters can make one name read as
     * another on the call popup. Persian and the Indian scripts spell with a
     * joiner between two of their own letters, so that one stays.
     */
    private fun withoutHiddenCharacters(raw: String): String {
        val codePoints = raw.codePoints().toArray()
        return buildString(raw.length) {
            codePoints.forEachIndexed { index, cp ->
                val spelling = cp in JOINERS && spellsWithJoiners(codePoints.getOrNull(index - 1)) && spellsWithJoiners(codePoints.getOrNull(index + 1))
                if (spelling || !SmsTextNormalizer.isInvisible(cp)) appendCodePoint(cp)
            }
        }
    }

    private fun spellsWithJoiners(cp: Int?): Boolean = cp != null && Character.UnicodeScript.of(cp) !in SCRIPTS_WITHOUT_JOINERS

    private fun parseCsv(text: String): List<Triple<String, String, String>> {
        val lines =
            text
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") }
                .toList()
        if (lines.isEmpty()) return emptyList()
        val header = CsvLine.split(lines.first()).map { it.lowercase() }
        val hasHeader = header.any { it in numberFields }
        val numberIndex = if (hasHeader) header.indexOfFirst { it in numberFields } else 0
        val labelIndex = if (hasHeader) header.indexOfFirst { it in labelFields } else 1
        val categoryIndex = if (hasHeader) header.indexOfFirst { it in categoryFields } else 2
        val data = if (hasHeader) lines.drop(1) else lines
        if (data.size > MAX_LABEL_LIST_ROWS) tooManyRows()
        return data.map { line ->
            val cells = CsvLine.split(line)
            Triple(cells.getOrNull(numberIndex).orEmpty(), cells.getOrNull(labelIndex).orEmpty(), cells.getOrNull(categoryIndex).orEmpty())
        }
    }

    private fun parseJson(text: String): List<Triple<String, String, String>> =
        try {
            val reader = JsonReader.of(Buffer().writeUtf8(text))
            when (reader.peek()) {
                JsonReader.Token.BEGIN_ARRAY -> {
                    readArray(reader)
                }

                JsonReader.Token.BEGIN_OBJECT -> {
                    var rows: List<Triple<String, String, String>>? = null
                    reader.beginObject()
                    while (reader.hasNext()) {
                        if (reader.nextName().lowercase() in arrayFields && rows == null) rows = readArray(reader) else reader.skipValue()
                    }
                    reader.endObject()
                    rows ?: invalid()
                }

                else -> {
                    invalid()
                }
            }
        } catch (e: ExternalBlocklistValidationException) {
            throw e
        } catch (e: Exception) {
            throw ExternalBlocklistValidationException(ExternalBlocklistFailureReason.INVALID_FORMAT, "Label list JSON is invalid: ${e.message.orEmpty()}", e)
        }

    private fun readArray(reader: JsonReader): List<Triple<String, String, String>> {
        val rows = mutableListOf<Triple<String, String, String>>()
        reader.beginArray()
        while (reader.hasNext()) {
            if (rows.size >= MAX_LABEL_LIST_ROWS) tooManyRows()
            if (reader.peek() == JsonReader.Token.BEGIN_OBJECT) {
                var number = ""
                var label = ""
                var category = ""
                reader.beginObject()
                while (reader.hasNext()) {
                    val field = reader.nextName().lowercase()
                    val value =
                        when (reader.peek()) {
                            JsonReader.Token.STRING, JsonReader.Token.NUMBER -> reader.nextString()
                            else -> null.also { reader.skipValue() }
                        }
                    when {
                        value == null -> Unit
                        field in numberFields && number.isEmpty() -> number = value
                        field in labelFields && label.isEmpty() -> label = value
                        field in categoryFields && category.isEmpty() -> category = value
                    }
                }
                reader.endObject()
                rows += Triple(number, label, category)
            } else {
                reader.skipValue()
                rows += Triple("", "", "")
            }
        }
        reader.endArray()
        return rows
    }

    private fun tooManyRows(): Nothing = throw ExternalBlocklistValidationException(ExternalBlocklistFailureReason.ROW_LIMIT, "Label list has more than $MAX_LABEL_LIST_ROWS rows")

    private fun invalid(): Nothing = throw ExternalBlocklistValidationException(ExternalBlocklistFailureReason.INVALID_FORMAT, "Label list JSON has no rows")
}
