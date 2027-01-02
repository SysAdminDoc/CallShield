package com.sysadmindoc.callshield.data

import com.squareup.moshi.JsonReader
import com.sysadmindoc.callshield.data.model.SmsKeywordRule
import okio.Buffer
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** One keyword from an import file, cleaned up and ready to become a rule. */
data class KeywordTransferEntry(
    val keyword: String,
    val description: String = "",
    val caseSensitive: Boolean = false,
    val ignoreAccents: Boolean = false,
)

/** What a keyword file held. [repeated] rows named a keyword an earlier row had, and [skipped] rows had none to use. */
internal data class KeywordTransferParse(
    val entries: List<KeywordTransferEntry>,
    val repeated: Int,
    val skipped: Int,
)

/** A file that isn't a keyword list this app can read. */
internal open class KeywordListFormatException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

/** A keyword list with more rows than one import takes. */
internal class KeywordListTooLongException : KeywordListFormatException("More than ${KeywordListParser.MAX_KEYWORDS} keywords")

/**
 * Reads keyword lists: the files [KeywordListTransfer] writes, and the ones
 * people write by hand or save from a spreadsheet.
 *
 * - TXT is one keyword per line. Lines starting with `#` are left out, and
 *   `\#` stands for a keyword that starts with one.
 * - CSV is `keyword,description,case_sensitive,ignore_accents`, split by
 *   commas, semicolons (what spreadsheets save where the comma is the decimal
 *   mark) or tabs. A header row may put the columns in any order.
 * - JSON is an object with an `entries` array, or a bare array, of strings or
 *   of objects with the CSV's names.
 */
internal object KeywordListParser {
    enum class FileKind { TXT, CSV, JSON }

    /**
     * Rows one import takes, 5,000 in the strings too. Every rule is compared
     * with every text that comes in, so this is far under the number lists' cap.
     */
    const val MAX_KEYWORDS = 5_000
    const val MAX_KEYWORD_LENGTH = 200
    const val MAX_DESCRIPTION_LENGTH = 200

    private enum class Field { KEYWORD, DESCRIPTION, CASE_SENSITIVE, IGNORE_ACCENTS }

    private class Row(
        val keyword: String,
        val description: String = "",
        val caseSensitive: Boolean? = null,
        val ignoreAccents: Boolean? = null,
    )

    /**
     * [bytes] as text with `\n` line ends: UTF-8, or windows-1252 when they
     * aren't valid UTF-8, which is what Excel writes on a Western European PC.
     * Every byte string is some windows-1252 text, so one that then holds
     * control characters is another kind of file and is refused.
     */
    fun decode(bytes: ByteArray): String {
        val utf8 =
            try {
                Charsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            } catch (_: CharacterCodingException) {
                null
            }
        val text = (utf8 ?: String(bytes, Charset.forName("windows-1252"))).removePrefix(BYTE_ORDER_MARK)
        val notText = text.any { it == '\u0000' || (utf8 == null && (it == REPLACEMENT || (it.isISOControl() && it !in TEXT_CONTROLS))) }
        val start = text.trimStart().take(LONGEST_SIGNATURE).lowercase()
        if (notText || OTHER_DOCUMENTS.any { start.startsWith(it) }) throw KeywordListFormatException("Not a text list")
        return text.replace("\r\n", "\n").replace('\r', '\n')
    }

    /** Reads [text] as the [kind] its name says, or as what it looks like when the name doesn't say. */
    fun parse(
        text: String,
        kind: FileKind? = null,
    ): KeywordTransferParse =
        clean(
            when {
                kind == FileKind.JSON || looksLikeJson(text) -> KeywordJson.read(text)
                else -> readTable(text, kind) ?: readLines(text)
            },
        )

    private fun clean(rows: List<Row>): KeywordTransferParse {
        val entries = LinkedHashMap<String, KeywordTransferEntry>()
        var skipped = 0
        var repeated = 0
        rows.forEach { row ->
            val keyword = oneLine(row.keyword)
            val key = SmsKeywordRule.listKey(keyword)
            when {
                !isUsable(keyword) -> {
                    skipped++
                }

                key in entries -> {
                    repeated++
                }

                else -> {
                    entries[key] =
                        KeywordTransferEntry(
                            keyword = keyword,
                            description = oneLine(row.description).take(MAX_DESCRIPTION_LENGTH).trimEnd { it.isHighSurrogate() },
                            caseSensitive = row.caseSensitive ?: false,
                            // With no word from the file, "alfândega" catches "alfandega" too. A keyword matches
                            // inside words, so a short one keeps its accents: "ano" is in "verano".
                            ignoreAccents = row.ignoreAccents ?: (SmsTextNormalizer.hasAccents(keyword) && characters(keyword) > SHORT_KEYWORD_LENGTH),
                        )
                }
            }
        }
        return KeywordTransferParse(entries.values.toList(), repeated, skipped)
    }

    /**
     * A keyword of one character, whatever the script, would flag most texts.
     * Accents and invisible characters don't count. A replacement character
     * means the file was damaged before it got here.
     */
    private fun isUsable(keyword: String): Boolean {
        if (keyword.length > MAX_KEYWORD_LENGTH || REPLACEMENT in keyword) return false
        return characters(keyword) > 1
    }

    /** How many characters a keyword has once its accents, spaces and invisible characters are left out. */
    private fun characters(keyword: String): Long =
        SmsTextNormalizer
            .fold(keyword)
            .codePoints()
            .filter { !Character.isWhitespace(it) && !Character.isSpaceChar(it) && Character.getType(it) !in MARKS }
            .count()

    private fun oneLine(raw: String): String = raw.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()

    private fun readLines(text: String): List<Row> =
        text
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { line -> Row(if (isEscapedHash(line)) line.drop(1) else line) }
            .capped()

    /** `\#sale` in a TXT file is the keyword `#sale`, and `\\#sale` is `\#sale`. */
    fun isEscapedHash(line: String): Boolean = line.startsWith('\\') && line.trimStart('\\').startsWith('#')

    /**
     * The rows of [text] as a table, or null when it isn't one. A file not
     * named .csv counts only with a header, or a TXT phrase with a comma in it
     * would be cut down to its first words.
     */
    private fun readTable(
        text: String,
        kind: FileKind?,
    ): List<Row>? {
        val separator = separatorOf(text)
        val rows = CsvRecords(text, separator).rows()
        val fields = rows.firstOrNull().orEmpty().map(::fieldOf)
        val named = fields.filterNotNull().distinct().size
        val hasHeader = named > 1 || Field.KEYWORD in fields
        if (kind != FileKind.CSV && named < 2) return null
        if (!hasHeader && isNumberList(rows.firstOrNull().orEmpty())) throw KeywordListFormatException("A list of numbers")
        val columns = Field.entries.associateWith { field -> if (hasHeader) fields.indexOf(field) else field.ordinal }
        // "Mot-clé;description;case_sensitive": the column it can't name is the keyword.
        val keywordColumn = columns.getValue(Field.KEYWORD).takeIf { it >= 0 } ?: fields.indexOf(null)
        return rows
            .drop(if (hasHeader) 1 else 0)
            .map { cells ->
                val cell = { field: Field -> KeywordListTransfer.unguard(cells.getOrNull(columns.getValue(field)).orEmpty()) }
                Row(
                    keyword = KeywordListTransfer.unguard(cells.getOrNull(keywordColumn).orEmpty()),
                    description = cell(Field.DESCRIPTION),
                    caseSensitive = booleanOf(cell(Field.CASE_SENSITIVE)),
                    ignoreAccents = booleanOf(cell(Field.IGNORE_ACCENTS)),
                )
            }.capped()
    }

    /** The blocked or trusted list's own export, picked here by mistake, would turn every number into a keyword. */
    private fun isNumberList(first: List<String>): Boolean = first.size > 1 && first.any { nameOf(it) in NUMBER_NAMES }

    /**
     * The separator whose header reads as one, or the one that splits the first
     * lines most plainly. A comma or semicolon with a space after it may be
     * punctuation, so it counts for less. On a tie the semicolon wins: read
     * wrongly, it makes a keyword too long to match, and a comma one too short.
     */
    private fun separatorOf(text: String): Char {
        val withHeader =
            SEPARATORS.firstOrNull { separator ->
                val header = CsvRecords(text, separator).rows().firstOrNull().orEmpty()
                header.mapNotNullTo(HashSet(), ::fieldOf).size > 1
            }
        if (withHeader != null) return withHeader
        val sample =
            text
                .lineSequence()
                .filter { it.isNotBlank() }
                .take(SAMPLE_LINES)
                .toList()
        return SEPARATORS.maxBy { separator -> sample.sumOf { plainness(it, separator) } }
    }

    private fun plainness(
        line: String,
        separator: Char,
    ): Int {
        var quoted = false
        var best = 0
        line.forEachIndexed { index, char ->
            if (char == '"') quoted = !quoted
            if (char == separator && !quoted) best = maxOf(best, if (line.getOrNull(index + 1) == ' ') 1 else 2)
        }
        return best
    }

    /** `{` and `[` start JSON only before what JSON allows there, so "[Urgent] pay now" stays a line of text. */
    private fun looksLikeJson(text: String): Boolean {
        val start = text.trimStart().take(LOOK_AHEAD)
        val next = start.drop(1).trimStart().firstOrNull() ?: return false
        return when (start.first()) {
            '{' -> next == '"' || next == '}'
            '[' -> next == '"' || next == '{' || next == ']'
            else -> false
        }
    }

    private fun <T> Sequence<T>.capped(): List<T> {
        val rows = take(MAX_KEYWORDS + 1).toList()
        if (rows.size > MAX_KEYWORDS) throw KeywordListTooLongException()
        return rows
    }

    private fun fieldOf(name: String): Field? = FIELD_NAMES[nameOf(name)]

    /** "Palavra-chave", "case_sensitive" and "caseSensitive" without case, accents and punctuation. */
    private fun nameOf(cell: String): String = plain(cell).filter { it.isLetter() }

    private fun booleanOf(cell: String): Boolean? =
        when (plain(cell)) {
            in YES -> true
            in NO -> false
            else -> null
        }

    private fun plain(text: String): String = SmsTextNormalizer.foldAccents(SmsTextNormalizer.fold(text)).lowercase().trim()

    private object KeywordJson {
        fun read(text: String): List<Row> =
            try {
                val reader = JsonReader.of(Buffer().writeUtf8(text))
                val rows =
                    when (reader.peek()) {
                        JsonReader.Token.BEGIN_ARRAY -> readEntries(reader)
                        JsonReader.Token.BEGIN_OBJECT -> readObject(reader)
                        else -> null
                    }
                if (rows == null || reader.peek() != JsonReader.Token.END_DOCUMENT) throw KeywordListFormatException("Not one list of keywords")
                rows
            } catch (e: KeywordListFormatException) {
                throw e
            } catch (e: Exception) {
                throw KeywordListFormatException("Invalid JSON: ${e.message.orEmpty()}", e)
            }

        private fun readObject(reader: JsonReader): List<Row>? {
            var rows: List<Row>? = null
            reader.beginObject()
            while (reader.hasNext()) {
                val isList = nameOf(reader.nextName()) in LIST_NAMES
                if (isList && reader.peek() == JsonReader.Token.BEGIN_ARRAY) rows = readEntries(reader) else reader.skipValue()
            }
            reader.endObject()
            return rows
        }

        private fun readEntries(reader: JsonReader): List<Row> {
            val rows = mutableListOf<Row>()
            reader.beginArray()
            while (reader.hasNext()) {
                if (rows.size >= MAX_KEYWORDS) throw KeywordListTooLongException()
                rows += if (reader.peek() == JsonReader.Token.BEGIN_OBJECT) readEntry(reader) else Row(readText(reader).orEmpty())
            }
            reader.endArray()
            return rows
        }

        private fun readEntry(reader: JsonReader): Row {
            val values = mutableMapOf<Field, String>()
            reader.beginObject()
            while (reader.hasNext()) {
                val field = fieldOf(reader.nextName())
                val value = readText(reader)
                if (field != null && value != null) values[field] = value
            }
            reader.endObject()
            return Row(
                keyword = values[Field.KEYWORD].orEmpty(),
                description = values[Field.DESCRIPTION].orEmpty(),
                caseSensitive = values[Field.CASE_SENSITIVE]?.let(::booleanOf),
                ignoreAccents = values[Field.IGNORE_ACCENTS]?.let(::booleanOf),
            )
        }

        private fun readText(reader: JsonReader): String? =
            when (reader.peek()) {
                JsonReader.Token.STRING, JsonReader.Token.NUMBER -> {
                    reader.nextString()
                }

                JsonReader.Token.BOOLEAN -> {
                    reader.nextBoolean().toString()
                }

                else -> {
                    reader.skipValue()
                    null
                }
            }
    }

    private const val SHORT_KEYWORD_LENGTH = 3L
    private const val SAMPLE_LINES = 20
    private const val LOOK_AHEAD = 200
    private const val REPLACEMENT = '\uFFFD'
    private const val TEXT_CONTROLS = "\t\n\r\u000C\u001A"
    private val BYTE_ORDER_MARK = Char(0xFEFF).toString()

    /** In the order a tie is settled. */
    private val SEPARATORS = listOf(';', '\t', ',')

    /** How a web page, an RTF document and a PDF start; saved with a list's name, each line would become a keyword. */
    private val OTHER_DOCUMENTS = listOf("<!doctype", "<html", "<?xml", "{\\rtf", "%pdf-")
    private const val LONGEST_SIGNATURE = 9

    private val MARKS = setOf(Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt())

    /** Header and field names in the app's languages, as [nameOf] leaves them. */
    private val FIELD_NAMES: Map<String, Field> =
        mapOf(
            Field.KEYWORD to
                "keyword keywords word words term terms phrase phrases palavra palavras palavrachave palavraschave termo frase frases " +
                "expressao palabra palabras palabraclave palabrasclave termino expresion kelime anahtarkelime anahtarkelimeler ifade " +
                "关键词 关键字 短语",
            Field.DESCRIPTION to
                "description desc note notes comment comments descricao nota notas observacao observacoes comentario descripcion aciklama " +
                "说明 描述 备注",
            Field.CASE_SENSITIVE to
                "casesensitive case matchcase maiusculas distinguemaiusculas diferenciamaiusculas distinguemayusculas distinguirmayusculas " +
                "mayusculas buyukkucukharf buyukkucukharfeduyarli 区分大小写",
            Field.IGNORE_ACCENTS to
                "ignoreaccents ignoresaccents ignoreaccent accents accent ignoraracentos ignoraacentos acentos aksanlariyoksay 忽略变音符号",
        ).flatMap { (field, names) -> names.split(' ').map { it to field } }.toMap()

    private val LIST_NAMES = setOf("entries", "keywords", "rules", "words", "palavras", "palabras")
    private val NUMBER_NAMES = setOf("number", "numbers", "phone", "phonenumber", "msisdn", "numero", "telefone", "telefono")

    /** What a cell can say, with the words Excel writes for TRUE and FALSE in the app's languages. */
    private val YES = "true 1 yes y on sim s si verdadeiro verdadero evet dogru 是".split(' ').toSet()
    private val NO = "false 0 no n off nao falso hayir yanlis 否".split(' ').toSet()
}
