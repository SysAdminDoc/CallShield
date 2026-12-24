package com.sysadmindoc.callshield.i18n

import android.util.Xml
import com.sysadmindoc.callshield.i18n.LanguageFileException.Problem
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/**
 * A zipped language file (issue #7): one JSON language file, or Android
 * resource files for one language, values-xx/strings.xml and optionally
 * values-xx/plurals.xml at any depth, the way translation tools hand them
 * out. Either comes back as a JSON language file, so the import checks it,
 * reports on it and stores it exactly as it does a .json file.
 *
 * The archive is untrusted. It's read as a stream and nothing is written to
 * disk under an entry's name; the entry count, the size of the kept files
 * together and the total unpacked size are capped, so a zip bomb stops at the
 * cap and memory never holds more than one language file's worth; XML with a
 * DOCTYPE is refused before the parser sees it, so no entity is declared or
 * expanded. Every other file in the archive is read past and ignored.
 */
internal object LanguageFileArchive {
    const val MAX_ENTRIES = 2_000
    const val MAX_UNPACKED_BYTES = 16 * 1024 * 1024

    /** The zip itself: files stored without compression, plus room for the entries' names. */
    const val MAX_ARCHIVE_BYTES = MAX_UNPACKED_BYTES + 1024 * 1024
    private const val BUFFER_BYTES = 16 * 1024
    private const val VALUES_PREFIX = "values-"
    private const val RESOURCE_PREFIX = "b+"
    private const val MAC_METADATA_DIRECTORY = "__MACOSX"
    private const val MAC_METADATA_PREFIX = "._"
    private const val INVALID_PATH_MESSAGE = "Invalid zip entry path"
    private val RESOURCE_FILES = setOf("strings.xml", "plurals.xml")
    private val LANGUAGE = Regex("[a-z]{2,3}")
    private val REGION = Regex("r[A-Z]{2}")

    /** A zip's local file header, or the end record an empty zip is made of. */
    fun isZip(data: ByteArray): Boolean =
        data.size >= 4 &&
            data[0] == 'P'.code.toByte() &&
            data[1] == 'K'.code.toByte() &&
            ((data[2].toInt() == 3 && data[3].toInt() == 4) || (data[2].toInt() == 5 && data[3].toInt() == 6))

    /** The JSON language file [data] holds, or the one its resource files make. */
    fun languageFileJson(data: ByteArray): ByteArray {
        val contents = read(data)
        val languages = contents.resources.keys
        when {
            contents.json.isEmpty() && languages.isEmpty() -> refuse(Problem.ARCHIVE_EMPTY, "No language file in the zip")
            contents.json.size + languages.size > 1 -> refuse(Problem.ARCHIVE_LANGUAGES, "More than one language file in the zip")
        }
        contents.json.firstOrNull()?.let { return it }
        val language = languages.single()
        return toJson(language, contents.resources.getValue(language))
    }

    private class Contents(
        val json: MutableList<ByteArray> = mutableListOf(),
        /** Resource files by the language their folder names, in archive order. */
        val resources: LinkedHashMap<String, MutableList<ByteArray>> = LinkedHashMap(),
    )

    private class ReadCounters {
        var entries = 0
        var unpacked = 0L
        var keptBytes = 0L
    }

    private fun read(data: ByteArray): Contents {
        val contents = Contents()
        val buffer = ByteArray(BUFFER_BYTES)
        val counters = ReadCounters()
        try {
            ZipInputStream(ByteArrayInputStream(data)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    readZipEntry(zip, entry, buffer, counters, contents)
                    entry = zip.nextEntry
                }
            }
        } catch (e: ZipException) {
            // Android 14 and later refuse a path that leaves the archive before the app sees the entry.
            val problem = if (e.message.orEmpty().startsWith(INVALID_PATH_MESSAGE)) Problem.ARCHIVE_PATH else Problem.ARCHIVE
            refuse(problem, "Not a zip that can be read", e)
        } catch (e: IOException) {
            refuse(Problem.ARCHIVE, "Not a zip that can be read", e)
        } catch (e: IllegalArgumentException) {
            // An entry name that isn't valid in the archive's encoding.
            refuse(Problem.ARCHIVE, "Not a zip that can be read", e)
        }
        return contents
    }

    private fun readZipEntry(
        zip: ZipInputStream,
        entry: java.util.zip.ZipEntry,
        buffer: ByteArray,
        counters: ReadCounters,
        contents: Contents,
    ) {
        if (++counters.entries > MAX_ENTRIES) refuse(Problem.ARCHIVE_SIZE, "More than $MAX_ENTRIES entries")
        val name = entry.name
        if (isUnsafe(name)) refuse(Problem.ARCHIVE_PATH, "Entry path leaves the archive")
        val language = if (entry.isDirectory) null else resourceLanguage(name)
        val kept = !entry.isDirectory && (language != null || isJson(name))
        val out = if (kept) ByteArrayOutputStream() else null
        copyEntryBytes(zip, buffer, counters, out)
        when {
            out == null -> Unit
            language != null -> contents.resources.getOrPut(language) { mutableListOf() } += out.toByteArray()
            else -> contents.json += out.toByteArray()
        }
    }

    private fun copyEntryBytes(
        zip: ZipInputStream,
        buffer: ByteArray,
        counters: ReadCounters,
        out: ByteArrayOutputStream?,
    ) {
        while (true) {
            val count = zip.read(buffer)
            if (count < 0) break
            counters.unpacked += count
            if (counters.unpacked > MAX_UNPACKED_BYTES) refuse(Problem.ARCHIVE_SIZE, "Unpacks to more than $MAX_UNPACKED_BYTES bytes")
            if (out != null) {
                counters.keptBytes += count
                if (counters.keptBytes > LanguageFileReader.MAX_FILE_BYTES) {
                    refuse(Problem.ARCHIVE_SIZE, "Its language files are larger than ${LanguageFileReader.MAX_FILE_BYTES} bytes")
                }
                out.write(buffer, 0, count)
            }
        }
    }

    // Absolute, drive-letter and parent-directory paths, whichever separator they use.
    private fun isUnsafe(name: String): Boolean {
        val segments = name.split('/', '\\')
        return name.startsWith("/") ||
            name.startsWith("\\") ||
            (name.length >= 2 && name[1] == ':') ||
            segments.any { it == ".." }
    }

    // A Mac's copy of each file's metadata, beside the real file in many zips.
    private fun isMacMetadata(segments: List<String>): Boolean = segments.any { it == MAC_METADATA_DIRECTORY } || segments.last().startsWith(MAC_METADATA_PREFIX)

    private fun isJson(name: String): Boolean {
        val segments = name.split('/', '\\')
        return !isMacMetadata(segments) && segments.last().lowercase(Locale.ROOT).endsWith(".json")
    }

    /** The language of a strings.xml or plurals.xml in a values-xx folder; null for any other file, English included. */
    private fun resourceLanguage(name: String): String? {
        val segments = name.split('/', '\\')
        if (segments.size < 2 || isMacMetadata(segments) || segments.last() !in RESOURCE_FILES) return null
        val tag = languageOfFolder(segments[segments.size - 2]) ?: return null
        return tag.takeUnless { it == "en" || it.startsWith("en-") }
    }

    // values-ru, values-pt-rBR and values-b+sr+Latn; values-night and values-v31 name no language.
    private fun languageOfFolder(folder: String): String? {
        if (!folder.startsWith(VALUES_PREFIX)) return null
        val qualifiers = folder.removePrefix(VALUES_PREFIX).split('-')
        val first = qualifiers.first()
        if (first.startsWith(RESOURCE_PREFIX)) return LanguageFileReader.normalizeCode(first.removePrefix(RESOURCE_PREFIX).replace('+', '-'))
        if (!LANGUAGE.matches(first)) return null
        val region = qualifiers.getOrNull(1)?.takeIf { REGION.matches(it) }?.substring(1)
        return LanguageFileReader.normalizeCode(if (region == null) first else "$first-$region")
    }

    private fun toJson(
        language: String,
        files: List<ByteArray>,
    ): ByteArray {
        val strings = LinkedHashMap<String, String>()
        val plurals = LinkedHashMap<String, Map<String, String>>()
        files.forEach { readResources(it, strings, plurals) }
        val translations = JSONObject()
        strings.forEach { (name, text) -> translations.put(name, JSONObject().put("translation", text)) }
        plurals.forEach { (name, forms) -> if (!translations.has(name)) translations.put(name, JSONObject().put("translation", JSONObject(forms))) }
        return JSONObject()
            .put("schema_version", LanguageFileReader.SCHEMA_VERSION)
            .put("language_code", language)
            .put("language_name", nativeName(language))
            .put("translations", translations)
            .toString()
            .toByteArray(Charsets.UTF_8)
    }

    private fun nativeName(language: String): String {
        val locale = Locale.forLanguageTag(language)
        val name = locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
        return name.takeIf { it.isNotBlank() && it.length <= LanguageFileReader.MAX_NAME_CHARS && LanguageFileReader.isCleanLabel(it) } ?: language
    }

    /** Every string and plural of one resources file; a name seen before keeps its first text. */
    private fun readResources(
        data: ByteArray,
        strings: MutableMap<String, String>,
        plurals: MutableMap<String, Map<String, String>>,
    ) {
        val xml = decodeUtf8(data).let { if (it.firstOrNull()?.code == BYTE_ORDER_MARK) it.substring(1) else it }
        // A DOCTYPE is how an entity gets declared; a resources file has no use for one.
        if (xml.contains("<!DOCTYPE") || xml.contains("<!ENTITY")) refuse(Problem.ARCHIVE_XML, "DOCTYPE or ENTITY in a resources file")
        try {
            val parser = Xml.newPullParser()
            parser.setInput(StringReader(xml))
            var event = parser.next()
            if (event != XmlPullParser.START_TAG || parser.name != "resources") return
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.depth == 2) {
                    readResourceElement(parser, strings, plurals)
                }
                event = parser.next()
            }
        } catch (e: XmlPullParserException) {
            refuse(Problem.ARCHIVE_XML, "Not well-formed XML", e)
        } catch (e: IOException) {
            refuse(Problem.ARCHIVE_XML, "Not well-formed XML", e)
        }
    }

    private fun readResourceElement(
        parser: XmlPullParser,
        strings: MutableMap<String, String>,
        plurals: MutableMap<String, Map<String, String>>,
    ) {
        val name = parser.getAttributeValue(null, "name") ?: return
        when (parser.name) {
            "string" -> readText(parser)?.let { strings.putIfAbsent(name, it) }
            "plurals" -> readForms(parser).takeIf { it.isNotEmpty() }?.let { plurals.putIfAbsent(name, it) }
        }
    }

    // At a <plurals> start tag; ends at its end tag.
    private fun readForms(parser: XmlPullParser): Map<String, String> {
        val depth = parser.depth
        val forms = LinkedHashMap<String, String>()
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT && !(event == XmlPullParser.END_TAG && parser.depth == depth)) {
            if (event == XmlPullParser.START_TAG && parser.depth == depth + 1 && parser.name == "item") {
                val quantity = parser.getAttributeValue(null, "quantity")
                val text = readText(parser)
                if (quantity != null && text != null) forms.putIfAbsent(quantity, text)
            }
            event = parser.next()
        }
        return forms
    }

    // At an element's start tag; ends at its end tag. Inline tags (<b>, <xliff:g>) keep only their text.
    private fun readText(parser: XmlPullParser): String? {
        val depth = parser.depth
        val raw = StringBuilder()
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT && !(event == XmlPullParser.END_TAG && parser.depth == depth)) {
            if (event == XmlPullParser.TEXT) raw.append(parser.text)
            event = parser.next()
        }
        return ResourceText.unescape(raw.toString())
    }

    private fun decodeUtf8(data: ByteArray): String =
        try {
            Charsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(data))
                .toString()
        } catch (e: CharacterCodingException) {
            throw LanguageFileException(Problem.ARCHIVE_XML, "Not UTF-8", e)
        }

    private const val BYTE_ORDER_MARK = 0xFEFF

    private fun refuse(
        problem: Problem,
        message: String,
        cause: Throwable? = null,
    ): Nothing = throw LanguageFileException(problem, message, cause)
}

/**
 * The text Android shows for a string resource's content, the way aapt2
 * compiles it: whitespace at both ends trimmed, runs of whitespace outside
 * double quotes made one space, the quotes themselves dropped, and the
 * backslash escapes for tab, newline, a unicode code point and the
 * characters that would otherwise mean something (apostrophe, quote, at,
 * question mark, hash, backslash) turned into what they stand for. An
 * apostrophe outside quotes, which aapt2 refuses, is kept as written. A
 * value that is a reference to another resource (@string/x, ?attr/y, @null)
 * has no text of its own here, so it comes back null and the app's own
 * text shows.
 */
internal object ResourceText {
    private const val UNICODE_DIGITS = 4
    private const val HEX = 16

    fun unescape(raw: String): String? {
        val text = raw.trim { it.isXmlSpace() }
        if (isReference(text)) return null
        val out = StringBuilder(text.length)
        var quoted = false
        var lastWasSpace = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            i++
            if (!quoted && c.isXmlSpace()) {
                if (!lastWasSpace) out.append(' ')
                lastWasSpace = true
                continue
            }
            lastWasSpace = false
            when {
                c == '\\' && i < text.length -> {
                    val next = text[i]
                    i++
                    when (next) {
                        't' -> {
                            out.append('\t')
                        }

                        'n' -> {
                            out.append('\n')
                        }

                        'u' -> {
                            val digits = text.substring(i, minOf(i + UNICODE_DIGITS, text.length))
                            val code = digits.takeIf { it.length == UNICODE_DIGITS }?.toIntOrNull(HEX)
                            if (code != null) {
                                out.append(code.toChar())
                                i += UNICODE_DIGITS
                            } else {
                                out.append(next)
                            }
                        }

                        else -> {
                            out.append(next)
                        }
                    }
                }

                c == '"' -> {
                    quoted = !quoted
                }

                else -> {
                    out.append(c)
                }
            }
        }
        return out.toString()
    }

    // isspace() over ASCII, which is what aapt2 collapses: not a no-break space.
    private fun Char.isXmlSpace(): Boolean = this == ' ' || this == '\t' || this == '\n' || this == '\r' || code == VERTICAL_TAB || code == FORM_FEED

    private fun isReference(text: String): Boolean {
        if (text == "@null" || text == "@empty") return true
        if (!(text.startsWith("@") || text.startsWith("?"))) return false
        return '/' in text && text.none { it.isXmlSpace() }
    }

    private const val VERTICAL_TAB = 0x0B
    private const val FORM_FEED = 0x0C
}
