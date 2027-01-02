package com.sysadmindoc.callshield.data

import com.squareup.moshi.JsonReader
import com.sysadmindoc.callshield.data.model.CallerLabel
import com.sysadmindoc.callshield.data.model.ExternalBlocklistSubscription
import com.sysadmindoc.callshield.data.model.ListNumberPlan
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.remote.withoutTrailingHostDot
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.Buffer
import java.io.BufferedReader
import java.io.File
import java.security.MessageDigest

internal enum class ExternalBlocklistFailureReason {
    UNSUPPORTED_URL,
    OVERSIZE,
    ROW_LIMIT,
    INVALID_FORMAT,
    EMPTY,
}

internal class ExternalBlocklistValidationException(
    val reason: ExternalBlocklistFailureReason,
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

internal data class ParsedExternalBlocklist(
    val id: String,
    val label: String,
    val url: String,
    val source: String,
    val format: String,
    val numbers: List<SpamNumber>,
    val skippedRows: Int,
    /** Hours between refreshes the list declares for itself, or 0 for none. */
    val declaredRefreshHours: Int = 0,
    /** How the catalog said to read the list's national numbers, kept for its refreshes. */
    val numberPlan: ListNumberPlan? = null,
    /** The catalog entry it was added from, or "" for a typed URL. */
    val catalogId: String = "",
    val kind: String = ExternalBlocklistSubscription.KIND_BLOCKLIST,
    /** A label list's labels, every number it names; [numbers] holds only the ones it blocks. */
    val labels: List<CallerLabel> = emptyList(),
    /** Numbers a YACB database had worth keeping that didn't fit under the label list row cap. */
    val leftOutRows: Int = 0,
    /** The fewest reports a row needed to be used. */
    val minReports: Int = 1,
    /** Whether any row said how many reports it has. */
    val countsReports: Boolean = false,
    /** Numbers left out because none of their rows has [minReports] reports. */
    val belowFloor: Int = 0,
)

private data class ExternalBlocklistRow(
    val number: String,
    val type: String = "subscription",
    val description: String = "",
    /** How many reports the list says the number has, or null when it doesn't say. */
    val reports: Int? = null,
)

internal data class LocalBlocklistEntry(
    val number: String,
    val type: String = "unknown",
    val description: String = "",
)

internal data class LocalBlocklistStreamStats(
    val format: String,
    val validRows: Int,
    val skippedRows: Int,
)

private data class CsvHeaderMapping(
    val hasHeader: Boolean,
    val numberIndex: Int,
    val typeIndex: Int,
    val descriptionIndex: Int,
)

@Suppress(
    "MagicNumber",
    "ReturnCount",
    "SwallowedException",
    "ThrowsCount",
    "TooGenericExceptionCaught",
    "TooManyFunctions",
)
internal object ExternalBlocklistParser {
    const val MAX_SUBSCRIPTION_BYTES = 1L * 1024L * 1024L
    const val MAX_SUBSCRIPTION_ROWS = 20_000
    const val MAX_LOCAL_IMPORT_BYTES = MAX_IMPORT_FILE_BYTES
    const val MAX_LOCAL_IMPORT_ROWS = 250_000
    private const val STREAM_READ_BUFFER_BYTES = 64 * 1024
    private const val MAX_REPORTS = 1_000_000.0

    // Spanish names too: Lista Hũ (Paraguay) exports "numero", "tipo" and "desc" or "Comentarios".
    // numeros-spam (Portugal) writes "e164" in its JSON and counts reports as "total".
    private val numberFields = setOf("number", "phone", "phone_number", "phoneNumber", "msisdn", "numero", "e164")
    private val typeFields = setOf("type", "category", "label", "tipo")
    private val descriptionFields = setOf("description", "comment", "name", "reason", "desc", "descripcion", "comentario", "comentarios")
    private val arrayFields = setOf("numbers", "blocklist", "entries", "data")

    private const val EXPIRES_HEADER_LINES = 50
    private val expiresLine = Regex("""^expires\s*:\s*(.+)$""", RegexOption.IGNORE_CASE)

    // A decimal such as "1.5 hours" is refused rather than read as "1", which
    // with no unit after it would mean days.
    private val expiresValue = Regex("""^(\d{1,5})(?![\d.])\s*([a-z]*)""", RegexOption.IGNORE_CASE)

    // Only after whitespace, so a CSV header cell like "#" and a URL's "//" stay put.
    private val trailingComment = Regex("""\s(#|//).*$""")

    /** Reads the list in [body], without the rows that have fewer than [minReports] reports. A row that doesn't say counts as one. */
    fun parse(
        rawUrl: String,
        rawLabel: String,
        body: String,
        minReports: Int = 1,
        normalizeNumber: (String) -> String,
    ): ParsedExternalBlocklist {
        val url = validateHttpUrl(rawUrl)
        requireBodyWithinCap(body)
        // The body is decoded without BOM handling, and a byte-order mark survives
        // trim(): it hid a JSON list's opening brace and a CSV list's header.
        val text = body.removePrefix("\uFEFF")
        val format = detectFormat(url, text)
        val rows =
            when (format) {
                "json" -> parseJsonRows(text)
                "csv" -> parseCsvRows(text)
                else -> parseTextRows(text)
            }
        val id = idForUrl(url)
        val source = ExternalBlocklistSubscription.sourceFor(id)
        val label = rawLabel.trim().ifBlank { url.toHttpUrlOrNull()?.host ?: "External blocklist" }
        val dedupeKeys = linkedSetOf<String>()
        val belowFloorKeys = hashSetOf<String>()
        var skippedRows = 0
        val numbers =
            rows.mapNotNull { row ->
                val normalizedNumber = normalizeNumber(row.number)
                val key = canonicalNumberKey(normalizedNumber)
                val reports = row.reports ?: 1
                val valid = normalizedNumber.isNotBlank() && key.isNotBlank()
                if (valid && reports < minReports) {
                    belowFloorKeys += key
                    null
                } else if (!valid || !dedupeKeys.add(key)) {
                    skippedRows++
                    null
                } else {
                    SpamNumber(
                        number = normalizedNumber,
                        type = row.type.trim().ifBlank { "subscription" },
                        reports = reports,
                        description = row.description.trim().ifBlank { label },
                        source = source,
                    )
                }
            }
        // Counted by number, as the app reports it: a number listed twice is one
        // number, and one that another row keeps isn't left out.
        val belowFloor = belowFloorKeys.count { it !in dedupeKeys }
        // A list whose every number is under the floor was read fine.
        if (numbers.isEmpty() && belowFloor == 0) {
            throw ExternalBlocklistValidationException(
                ExternalBlocklistFailureReason.EMPTY,
                "External blocklist did not contain any valid phone numbers",
            )
        }
        return ParsedExternalBlocklist(
            id = id,
            label = label,
            url = url,
            source = source,
            format = format,
            numbers = numbers,
            skippedRows = skippedRows,
            declaredRefreshHours = declaredRefreshHours(format, text) ?: 0,
            minReports = minReports,
            countsReports = rows.any { it.reports != null },
            belowFloor = belowFloor,
        )
    }

    /**
     * Streams a local CSV or TXT blocklist [file] line-by-line into bounded
     * chunks of [chunkSize] rows without materializing the full file in heap.
     *
     * Runs a streaming validation pass first (O(1) memory) so oversize files,
     * row-cap breaches, binary NUL bytes, malformed CSV quotes, or empty files
     * fail cleanly before any chunk is handed to [onChunk] (full rollback).
     */
    @Suppress("LongParameterList")
    suspend fun streamLocalCsvOrTextFile(
        file: File,
        maxBytes: Long = MAX_LOCAL_IMPORT_BYTES,
        maxRows: Int = MAX_LOCAL_IMPORT_ROWS,
        chunkSize: Int = IMPORT_TRANSACTION_CHUNK,
        normalizeNumber: (String) -> String,
        onChunk: suspend (List<LocalBlocklistEntry>) -> Unit,
    ): LocalBlocklistStreamStats {
        require(chunkSize > 0) { "chunkSize must be positive" }
        val validation = validateLocalCsvOrTextFile(file, maxBytes, maxRows, normalizeNumber)
        val batch = ArrayList<LocalBlocklistEntry>(chunkSize)
        val seenInBatch = HashSet<String>(chunkSize * 2)
        BufferedReader(file.inputStream().reader(Charsets.UTF_8), STREAM_READ_BUFFER_BYTES).use { reader ->
            emitLocalEntries(reader, validation.format, validation.mapping, normalizeNumber) { entry ->
                if (seenInBatch.add(entry.number)) {
                    batch.add(entry)
                    if (batch.size >= chunkSize) {
                        onChunk(batch.toList())
                        batch.clear()
                        seenInBatch.clear()
                    }
                }
            }
        }
        if (batch.isNotEmpty()) {
            onChunk(batch.toList())
            batch.clear()
        }
        return LocalBlocklistStreamStats(
            format = validation.format,
            validRows = validation.validRows,
            skippedRows = validation.skippedRows,
        )
    }

    private data class LocalStreamValidation(
        val format: String,
        val mapping: CsvHeaderMapping?,
        val validRows: Int,
        val skippedRows: Int,
    )

    private fun validateLocalCsvOrTextFile(
        file: File,
        maxBytes: Long,
        maxRows: Int,
        normalizeNumber: (String) -> String,
    ): LocalStreamValidation {
        if (file.length() > maxBytes) {
            throw ExternalBlocklistValidationException(
                ExternalBlocklistFailureReason.OVERSIZE,
                "Local blocklist exceeded $maxBytes byte cap",
            )
        }
        var format: String? = null
        var mapping: CsvHeaderMapping? = null
        var dataRows = 0
        var validRows = 0
        var skippedRows = 0
        BufferedReader(file.inputStream().reader(Charsets.UTF_8), STREAM_READ_BUFFER_BYTES).use { reader ->
            var firstLine = true
            while (true) {
                val rawLine = reader.readLine() ?: break
                if ('\u0000' in rawLine) {
                    throw ExternalBlocklistValidationException(
                        ExternalBlocklistFailureReason.INVALID_FORMAT,
                        "Local blocklist contains binary NUL bytes",
                    )
                }
                val cleaned = if (firstLine) rawLine.removePrefix("\uFEFF") else rawLine
                firstLine = false
                val trimmed = cleaned.trim()
                if (trimmed.isBlank() || trimmed.startsWith("#") || trimmed.startsWith("//")) continue
                if (format == null) {
                    val (detectedFormat, detectedMapping) = detectLocalFormat(trimmed)
                    format = detectedFormat
                    mapping = detectedMapping
                    if (mapping?.hasHeader == true) continue
                }
                dataRows++
                if (dataRows > maxRows) {
                    throw ExternalBlocklistValidationException(
                        ExternalBlocklistFailureReason.ROW_LIMIT,
                        "Local blocklist row count exceeded cap $maxRows",
                    )
                }
                val entry = parseLocalLine(trimmed, format, mapping, normalizeNumber)
                if (entry == null) skippedRows++ else validRows++
            }
        }
        val detected =
            format ?: throw ExternalBlocklistValidationException(
                ExternalBlocklistFailureReason.EMPTY,
                "Local blocklist did not contain any valid phone numbers",
            )
        if (validRows == 0) {
            throw ExternalBlocklistValidationException(
                ExternalBlocklistFailureReason.EMPTY,
                "Local blocklist did not contain any valid phone numbers",
            )
        }
        return LocalStreamValidation(detected, mapping, validRows, skippedRows)
    }

    private fun detectLocalFormat(firstDataLine: String): Pair<String, CsvHeaderMapping?> {
        if (firstDataLine.startsWith("{") || firstDataLine.startsWith("[")) {
            throw ExternalBlocklistValidationException(
                ExternalBlocklistFailureReason.INVALID_FORMAT,
                "Expected CSV or TXT blocklist, found JSON",
            )
        }
        val stripped = firstDataLine.replace(trailingComment, "")
        if (!stripped.contains(",")) return "txt" to null
        return "csv" to resolveCsvHeader(parseCsvLineStrict(firstDataLine))
    }

    private suspend fun emitLocalEntries(
        reader: BufferedReader,
        format: String,
        mapping: CsvHeaderMapping?,
        normalizeNumber: (String) -> String,
        emit: suspend (LocalBlocklistEntry) -> Unit,
    ) {
        var firstLine = true
        var headerSkipped = mapping?.hasHeader != true
        while (true) {
            val rawLine = reader.readLine() ?: break
            val cleaned = if (firstLine) rawLine.removePrefix("\uFEFF") else rawLine
            firstLine = false
            val trimmed = cleaned.trim()
            if (trimmed.isBlank() || trimmed.startsWith("#") || trimmed.startsWith("//")) continue
            if (!headerSkipped) {
                headerSkipped = true
                continue
            }
            parseLocalLine(trimmed, format, mapping, normalizeNumber)?.let { emit(it) }
        }
    }

    private fun parseLocalLine(
        trimmed: String,
        format: String,
        mapping: CsvHeaderMapping?,
        normalizeNumber: (String) -> String,
    ): LocalBlocklistEntry? {
        if (format == "csv") {
            val cells = parseCsvLineStrict(trimmed)
            val cols = mapping ?: CsvHeaderMapping(hasHeader = false, numberIndex = 0, typeIndex = -1, descriptionIndex = -1)
            val normalized = normalizeNumber(cells.getOrNull(cols.numberIndex).orEmpty())
            if (normalized.isBlank()) return null
            return LocalBlocklistEntry(
                number = normalized,
                type =
                    cells
                        .getOrNull(cols.typeIndex)
                        .orEmpty()
                        .trim()
                        .ifBlank { "unknown" },
                description =
                    cells
                        .getOrNull(cols.descriptionIndex)
                        .orEmpty()
                        .trim(),
            )
        }
        val rawNumber =
            trimmed
                .substringBefore('#')
                .substringBefore("//")
                .trim()
                .trim(',')
        val normalized = normalizeNumber(rawNumber)
        if (normalized.isBlank()) return null
        return LocalBlocklistEntry(number = normalized, type = "unknown", description = "")
    }

    private fun resolveCsvHeader(firstCells: List<String>): CsvHeaderMapping {
        val headerLookup = firstCells.map { it.trim().lowercase() }
        val lowerNumberFields = numberFields.map(String::lowercase)
        val hasHeader = headerLookup.any { it in lowerNumberFields }
        return CsvHeaderMapping(
            hasHeader = hasHeader,
            numberIndex = if (hasHeader) headerLookup.indexOfFirst { it in lowerNumberFields } else 0,
            typeIndex = if (hasHeader) headerLookup.indexOfFirst { it in typeFields } else -1,
            descriptionIndex = if (hasHeader) headerLookup.indexOfFirst { it in descriptionFields } else -1,
        )
    }

    private fun parseCsvLineStrict(line: String): List<String> {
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
        if (inQuotes) {
            throw ExternalBlocklistValidationException(
                ExternalBlocklistFailureReason.INVALID_FORMAT,
                "Malformed CSV line: unterminated quote",
            )
        }
        cells += current.toString().trim()
        return cells
    }

    /**
     * The refresh interval, in hours, that a list declares for itself, or null
     * when it declares none. This is uBlock Origin's `Expires:` convention:
     * text and CSV lists put it in a header comment (`# Expires: 12 hours`),
     * JSON lists in a top-level `"expires"` value. A bare number means days.
     */
    fun declaredRefreshHours(
        format: String,
        body: String,
    ): Int? {
        val declared =
            if (format == "json") {
                jsonExpires(body)
            } else {
                // A byte-order mark survives trim() and would hide a first-line header.
                body
                    .removePrefix("\uFEFF")
                    .lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .take(EXPIRES_HEADER_LINES)
                    .takeWhile { it.startsWith("#") || it.startsWith("//") }
                    .map { it.removePrefix("//").removePrefix("#").trim() }
                    .firstNotNullOfOrNull { expiresLine.find(it)?.groupValues?.get(1) }
            }
        return declared?.let(::expiresHours)
    }

    fun expiresHours(value: String): Int? {
        val match = expiresValue.find(value.trim()) ?: return null
        val amount = match.groupValues[1].toInt()
        if (amount <= 0) return null
        return when (match.groupValues[2].lowercase()) {
            "h", "hr", "hrs", "hour", "hours" -> amount
            "", "d", "day", "days" -> amount * 24
            else -> null
        }
    }

    private fun jsonExpires(body: String): String? =
        try {
            val reader = JsonReader.of(Buffer().writeUtf8(body))
            var value: String? = null
            if (reader.peek() == JsonReader.Token.BEGIN_OBJECT) {
                reader.beginObject()
                while (value == null && reader.hasNext()) {
                    if (reader.nextName() == "expires") value = reader.nextScalarString() else reader.skipValue()
                }
            }
            value
        } catch (e: Exception) {
            // The declaration is optional metadata; never fail a list over it.
            null
        }

    fun validateHttpUrl(rawUrl: String): String {
        val url =
            rawUrl.trim().toHttpUrlOrNull()
                ?: throw ExternalBlocklistValidationException(
                    ExternalBlocklistFailureReason.UNSUPPORTED_URL,
                    "External blocklist URL must be a valid HTTPS URL",
                )
        if (url.scheme != "https") {
            throw ExternalBlocklistValidationException(
                ExternalBlocklistFailureReason.UNSUPPORTED_URL,
                "External blocklist URL must use HTTPS",
            )
        }
        if (url.username.isNotBlank() || url.password.isNotBlank()) {
            throw ExternalBlocklistValidationException(
                ExternalBlocklistFailureReason.UNSUPPORTED_URL,
                "External blocklist URL must not include embedded credentials",
            )
        }
        return url
            .withoutTrailingHostDot()
            .newBuilder()
            .fragment(null)
            .build()
            .toString()
    }

    fun idForUrl(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString(separator = "") { byte -> "%02x".format(byte) }
    }

    fun canonicalNumberKey(number: String): String = number.trim()

    private fun requireBodyWithinCap(body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8).size.toLong()
        if (bytes > MAX_SUBSCRIPTION_BYTES) {
            throw ExternalBlocklistValidationException(
                ExternalBlocklistFailureReason.OVERSIZE,
                "External blocklist exceeded ${MAX_SUBSCRIPTION_BYTES} byte cap",
            )
        }
    }

    private fun detectFormat(
        url: String,
        body: String,
    ): String {
        val trimmed = body.trimStart()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) return "json"
        val path =
            url
                .toHttpUrlOrNull()
                ?.encodedPath
                .orEmpty()
                .lowercase()
        if (path.endsWith(".csv")) return "csv"
        val firstDataLine =
            body
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("//") }
                .orEmpty()
                .replace(trailingComment, "")
        // A comma in "212-555-0101 # spam, robocall" is the comment's, not a column.
        return if (firstDataLine.contains(",")) "csv" else "txt"
    }

    private fun parseTextRows(body: String): List<ExternalBlocklistRow> {
        val rows = mutableListOf<ExternalBlocklistRow>()
        body.lineSequence().forEach { line ->
            enforceRowCap(rows.size + 1)
            // Drop an inline comment, or its digits ("# 3 reports") would be
            // glued onto the number by the normalizer.
            val number =
                line
                    .substringBefore('#')
                    .substringBefore("//")
                    .trim()
            if (number.isNotBlank()) {
                rows += ExternalBlocklistRow(number)
            }
        }
        return rows
    }

    private fun parseCsvRows(body: String): List<ExternalBlocklistRow> {
        val lines =
            body
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("//") }
                .toList()
        if (lines.isEmpty()) return emptyList()

        val firstCells = parseCsvLine(lines.first())
        val headerLookup = firstCells.map { it.trim().lowercase() }
        val hasHeader = headerLookup.any { it in numberFields.map(String::lowercase) }
        val numberIndex = if (hasHeader) headerLookup.indexOfFirst { it in numberFields.map(String::lowercase) } else 0
        val typeIndex = if (hasHeader) headerLookup.indexOfFirst { it in typeFields } else -1
        val descriptionIndex = if (hasHeader) headerLookup.indexOfFirst { it in descriptionFields } else -1
        val reportsIndex = if (hasHeader) headerLookup.indexOf("reports").takeIf { it >= 0 } ?: headerLookup.indexOf("total") else -1
        val dataLines = if (hasHeader) lines.drop(1) else lines

        val rows = mutableListOf<ExternalBlocklistRow>()
        dataLines.forEach { line ->
            enforceRowCap(rows.size + 1)
            val cells = parseCsvLine(line)
            val number = cells.getOrNull(numberIndex).orEmpty()
            rows +=
                ExternalBlocklistRow(
                    number = number,
                    type = cells.getOrNull(typeIndex).orEmpty(),
                    description = cells.getOrNull(descriptionIndex).orEmpty(),
                    reports = reportCount(cells.getOrNull(reportsIndex).orEmpty()),
                )
        }
        return rows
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

    private fun parseJsonRows(body: String): List<ExternalBlocklistRow> {
        val reader = JsonReader.of(Buffer().writeUtf8(body))
        return try {
            when (reader.peek()) {
                JsonReader.Token.BEGIN_ARRAY -> readJsonArray(reader, 0)
                JsonReader.Token.BEGIN_OBJECT -> readJsonRootObject(reader)
                else -> invalidJson()
            }
        } catch (e: ExternalBlocklistValidationException) {
            throw e
        } catch (e: Exception) {
            throw ExternalBlocklistValidationException(
                ExternalBlocklistFailureReason.INVALID_FORMAT,
                "External blocklist JSON is invalid: ${e.message.orEmpty()}",
            )
        }
    }

    private fun readJsonRootObject(reader: JsonReader): List<ExternalBlocklistRow> {
        val rows = mutableListOf<ExternalBlocklistRow>()
        var singleRow: ExternalBlocklistRow? = null
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                in arrayFields -> {
                    rows += readJsonArray(reader, rows.size)
                }

                in numberFields -> {
                    val number = reader.nextScalarString()
                    singleRow = ExternalBlocklistRow(number = number)
                }

                else -> {
                    reader.skipValue()
                }
            }
        }
        reader.endObject()
        if (rows.isNotEmpty()) return rows
        return singleRow?.let(::listOf) ?: invalidJson()
    }

    private fun readJsonArray(
        reader: JsonReader,
        existingRows: Int,
    ): List<ExternalBlocklistRow> {
        val rows = mutableListOf<ExternalBlocklistRow>()
        reader.beginArray()
        while (reader.hasNext()) {
            enforceRowCap(existingRows + rows.size + 1)
            when (reader.peek()) {
                JsonReader.Token.STRING,
                JsonReader.Token.NUMBER,
                -> {
                    rows += ExternalBlocklistRow(reader.nextString())
                }

                JsonReader.Token.BEGIN_OBJECT -> {
                    rows += readJsonEntryObject(reader)
                }

                else -> {
                    reader.skipValue()
                    rows += ExternalBlocklistRow("")
                }
            }
        }
        reader.endArray()
        return rows
    }

    private fun readJsonEntryObject(reader: JsonReader): ExternalBlocklistRow {
        var number = ""
        var type = ""
        var description = ""
        var reports: Int? = null
        var total: Int? = null
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                in numberFields -> number = reader.nextScalarString()
                in typeFields -> type = reader.nextScalarString()
                in descriptionFields -> description = reader.nextScalarString()
                "reports" -> reports = reportCount(reader.nextScalarString())
                "total" -> total = reportCount(reader.nextScalarString())
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return ExternalBlocklistRow(number, type, description, reports ?: total)
    }

    /** A report count written as a number or as text, or null when it isn't a count of at least one. */
    private fun reportCount(text: String): Int? =
        text
            .trim()
            .toDoubleOrNull()
            ?.takeIf { it >= 1.0 }
            ?.coerceAtMost(MAX_REPORTS)
            ?.toInt()

    private fun JsonReader.nextScalarString(): String =
        when (peek()) {
            JsonReader.Token.STRING,
            JsonReader.Token.NUMBER,
            -> {
                nextString()
            }

            JsonReader.Token.BOOLEAN -> {
                nextBoolean().toString()
            }

            JsonReader.Token.NULL -> {
                nextNull<Unit>()
                ""
            }

            else -> {
                skipValue()
                ""
            }
        }

    private fun enforceRowCap(rows: Int) {
        if (rows > MAX_SUBSCRIPTION_ROWS) {
            throw ExternalBlocklistValidationException(
                ExternalBlocklistFailureReason.ROW_LIMIT,
                "External blocklist row count exceeded cap $MAX_SUBSCRIPTION_ROWS",
            )
        }
    }

    private fun invalidJson(): Nothing =
        throw ExternalBlocklistValidationException(
            ExternalBlocklistFailureReason.INVALID_FORMAT,
            "External blocklist JSON must be an array or an object with numbers",
        )
}
