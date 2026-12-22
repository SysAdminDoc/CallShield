package com.sysadmindoc.callshield.i18n

import com.sysadmindoc.callshield.i18n.LanguageFileException.Problem
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale

/** One entry's text: a plain string, or a plural's forms by CLDR category. */
internal sealed interface FileText {
    data class Single(
        val text: String,
    ) : FileText

    data class Forms(
        val forms: Map<String, String>,
    ) : FileText
}

internal class FileEntry(
    val original: FileText?,
    val translation: FileText,
)

/** A language file as read, before any entry is checked against the app's strings. */
internal class LanguageFile(
    val languageTag: String,
    val languageName: String,
    val translationVersion: Int,
    val translators: List<String>,
    val entries: Map<String, FileEntry>,
    /** Keys whose entry isn't in the expected shape, in file order. */
    val malformed: List<String>,
)

/** The whole file was refused. [problem] picks the message the user sees. */
class LanguageFileException(
    val problem: Problem,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    enum class Problem {
        /** Couldn't be opened, or too big. */
        READ,

        /** Not JSON, or not a language file. */
        FORMAT,

        /** No usable language_code or language_name. */
        LANGUAGE,

        /** A zip that can't be opened: damaged, encrypted, or not a zip. */
        ARCHIVE,

        /** A zip entry whose path leaves the archive. */
        ARCHIVE_PATH,

        /** A zip with no language file in it. */
        ARCHIVE_EMPTY,

        /** A zip with files for more than one language, or several JSON files. */
        ARCHIVE_LANGUAGES,

        /** A zip with too many entries, a kept file over the size cap, or too much unpacked data. */
        ARCHIVE_SIZE,

        /** A resources file in a zip that isn't UTF-8 XML without a DOCTYPE. */
        ARCHIVE_XML,
    }
}

/**
 * Reads AppManagerNG's language file format (schema_version 1), so one file
 * shape works for both apps and the same tools edit it:
 *
 * ```
 * {"schema_version": 1, "language_code": "ru", "language_name": "Русский",
 *  "translation_version": 1, "translators": [], "translations": {
 *    "key": {"original": "English", "translation": "..."},
 *    "plural_key": {"original": {"one": "...", "other": "..."},
 *                   "translation": {"one": "...", "few": "...", "many": "...", "other": "..."}}}}
 * ```
 *
 * Other fields (status, problem, made_with, instructions, debloat) are
 * ignored. The limits are AppManagerNG's, except that every English code is
 * refused, not only a bare "en": the app's own text is English.
 */
internal object LanguageFileReader {
    const val SCHEMA_VERSION = 1
    const val MAX_FILE_BYTES = 4 * 1024 * 1024
    const val MAX_TEXT_CHARS = 4000
    const val MAX_ENTRIES = 20_000
    const val MAX_NAME_CHARS = 64
    private const val MAX_TRANSLATORS = 20
    private const val MAX_TRANSLATOR_CHARS = 80
    private const val MAX_KEY_CHARS = 200
    private const val MAX_DEPTH = 8
    private const val BYTE_ORDER_MARK = 0xFEFF

    val QUANTITIES = listOf("zero", "one", "two", "few", "many", "other")

    private val CODE = Regex("([a-zA-Z]{2,3})(?:[-_]([a-zA-Z]{4}))?(?:[-_]([a-zA-Z]{2}|[0-9]{3}))?")
    private val KEY = Regex("[A-Za-z0-9_.]+")

    // A value read from an entry: absent, in the wrong shape, or text.
    private val MALFORMED = Any()

    fun read(data: ByteArray): LanguageFile {
        if (data.size > MAX_FILE_BYTES) refuse(Problem.READ, "File is ${data.size} bytes")
        val json = decodeUtf8(data).let { if (it.firstOrNull()?.code == BYTE_ORDER_MARK) it.substring(1) else it }
        if (nestingDepth(json) > MAX_DEPTH) refuse(Problem.FORMAT, "Nested too deeply")
        val root =
            try {
                JSONObject(json)
            } catch (e: JSONException) {
                throw LanguageFileException(Problem.FORMAT, "Not a JSON object", e)
            }
        val schema = root.opt("schema_version") as? Number ?: refuse(Problem.FORMAT, "No schema_version")
        if (schema.toInt() != SCHEMA_VERSION) refuse(Problem.FORMAT, "schema_version $schema")
        val translations = root.opt("translations") as? JSONObject ?: refuse(Problem.FORMAT, "No translations object")
        val code = (root.opt("language_code") as? String)?.let(::normalizeCode) ?: refuse(Problem.LANGUAGE, "language_code")
        if (code == "en" || code.startsWith("en-")) refuse(Problem.LANGUAGE, "English")
        val name = (root.opt("language_name") as? String)?.trim().orEmpty()
        if (name.isEmpty() || name.length > MAX_NAME_CHARS || !isCleanLabel(name)) refuse(Problem.LANGUAGE, "language_name")
        if (translations.length() > MAX_ENTRIES) refuse(Problem.READ, "Too many entries")

        val entries = LinkedHashMap<String, FileEntry>()
        val malformed = mutableListOf<String>()
        for (key in translations.keys()) {
            val entry = translations.opt(key) as? JSONObject
            val translation = entry?.let { readValue(it.opt("translation")) }
            val original = entry?.let { readValue(it.opt("original")) }
            when {
                key.length > MAX_KEY_CHARS || !KEY.matches(key) || entry == null -> malformed += key.take(MAX_KEY_CHARS)
                translation === MALFORMED || original === MALFORMED -> malformed += key
                translation is FileText && !translation.isBlank() -> entries[key] = FileEntry(original as? FileText, translation)
            }
        }
        return LanguageFile(
            languageTag = code,
            languageName = name,
            translationVersion = (root.opt("translation_version") as? Number)?.toInt()?.coerceAtLeast(0) ?: 0,
            translators = readTranslators(root.opt("translators")),
            entries = entries,
            malformed = malformed,
        )
    }

    /** `ll`, `ll-Ssss`, `ll-RR` or `ll-Ssss-RR` with the usual casing, or null for anything else. */
    fun normalizeCode(code: String): String? {
        val match = CODE.matchEntire(code.trim()) ?: return null
        val (languagePart, script, region) = match.destructured
        val language = languagePart.lowercase(Locale.ROOT)
        if (language in setOf("und", "zxx", "mul") || language.startsWith("qa")) return null
        return buildString {
            append(language)
            if (script.isNotEmpty()) append('-').append(script.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) })
            if (region.isNotEmpty()) append('-').append(region.uppercase(Locale.ROOT))
        }
    }

    /** Labels shown in a list: no control characters and no bidirectional overrides. */
    fun isCleanLabel(text: String): Boolean =
        text.none { c ->
            c.code < 0x20 || c.code in 0x7F..0x9F || c.code in 0x202A..0x202E || c.code in 0x2066..0x2069
        }

    private fun FileText.isBlank(): Boolean =
        when (this) {
            is FileText.Single -> text.isBlank()
            is FileText.Forms -> forms.values.all { it.isBlank() }
        }

    private fun readValue(value: Any?): Any? =
        when (value) {
            null, JSONObject.NULL -> null
            is String -> FileText.Single(value)
            is JSONObject -> readForms(value)
            else -> MALFORMED
        }

    private fun readForms(value: JSONObject): Any {
        val forms = LinkedHashMap<String, String>()
        for (quantity in QUANTITIES) {
            val form = value.opt(quantity) ?: continue
            forms[quantity] = form as? String ?: return MALFORMED
        }
        return if (forms.size == value.length()) FileText.Forms(forms) else MALFORMED
    }

    private fun readTranslators(value: Any?): List<String> {
        val array = value as? JSONArray ?: return emptyList()
        return (0 until array.length())
            .mapNotNull { (array.opt(it) as? String)?.trim() }
            .filter { it.isNotEmpty() && it.length <= MAX_TRANSLATOR_CHARS && isCleanLabel(it) }
            .take(MAX_TRANSLATORS)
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
            throw LanguageFileException(Problem.FORMAT, "Not UTF-8", e)
        }

    // Depth of {} and [] outside strings, so a hostile file can't recurse the parser deep.
    private fun nestingDepth(json: String): Int {
        var depth = 0
        var deepest = 0
        var inString = false
        var escaped = false
        for (c in json) {
            when {
                escaped -> escaped = false
                inString && c == '\\' -> escaped = true
                inString -> inString = c != '"'
                c == '"' -> inString = true
                c == '{' || c == '[' -> deepest = maxOf(deepest, ++depth)
                c == '}' || c == ']' -> depth--
            }
        }
        return deepest
    }

    private fun refuse(
        problem: Problem,
        message: String,
    ): Nothing = throw LanguageFileException(problem, message)
}
