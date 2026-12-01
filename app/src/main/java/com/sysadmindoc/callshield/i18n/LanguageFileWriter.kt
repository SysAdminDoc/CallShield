package com.sysadmindoc.callshield.i18n

import android.content.res.Resources
import android.icu.text.PluralRules
import java.util.Locale

/**
 * Writes the language file template the way AppManagerNG writes its own: a
 * fixed key order, two-space indent, one entry per string, and a status on
 * every entry that needs a translator's attention.
 */
internal object LanguageFileWriter {
    const val STATUS_MISSING = "missing"
    const val STATUS_OUTDATED = "outdated"
    const val STATUS_NEEDS_FIX = "needs_fix"
    const val STATUS_UNUSED = "unused"

    private const val LINE_SEPARATOR = 0x2028
    private const val PARAGRAPH_SEPARATOR = 0x2029
    private const val HEX_DIGITS = 4

    // Numbers tried when looking for one that picks a plural category in the target language.
    private val PLURAL_SAMPLES = (0..200).toList() + listOf(1_000, 1_000_000)

    private class Row(
        val translation: FileText,
        val status: String? = null,
        val previous: FileText? = null,
        val problem: String? = null,
    )

    /**
     * Every string and plural in [catalog] with its English, then the
     * translation: [checked]'s entry if the installed file has one, else
     * [shipped]'s text where it isn't the English, else empty and "missing".
     * Entries [checked] has for keys this version lacks follow as "unused", so
     * moving between app versions doesn't lose them.
     */
    @Suppress("LongParameterList")
    fun template(
        catalog: BaseCatalog,
        checked: CheckedFile?,
        target: Locale?,
        languageName: String,
        shipped: Resources?,
        madeWith: String,
        instructions: String,
    ): String {
        val quantities = quantitiesFor(target)
        val rules = target?.let { PluralRules.forLocale(it) }
        val file = checked?.file
        val out = StringBuilder(catalog.size * 112)
        out.append("{\n")
        out.key(1, "schema_version").append(LanguageFileReader.SCHEMA_VERSION).append(",\n")
        out.key(1, "language_code").string(file?.languageTag ?: target?.let { LanguageFileReader.normalizeCode(it.toLanguageTag()) }.orEmpty()).append(",\n")
        out.key(1, "language_name").string(languageName).append(",\n")
        out.key(1, "translation_version").append(file?.translationVersion ?: 0).append(",\n")
        out.key(1, "translators").append('[')
        file?.translators?.forEachIndexed { index, name ->
            if (index > 0) out.append(", ")
            out.string(name)
        }
        out.append("],\n")
        out.key(1, "made_with").string(madeWith).append(",\n")
        out.key(1, "instructions").string(instructions).append(",\n")
        out.key(1, "translations").append('{')
        var first = true
        for (key in (catalog.strings.keys + catalog.plurals.keys).sorted()) {
            val base = catalog.strings[key]
            val original = base?.let { FileText.Single(it.english) } ?: FileText.Forms(catalog.plurals.getValue(key).english)
            val row =
                checked?.let { fileRow(it, key, original is FileText.Forms, quantities) }
                    ?: shippedRow(catalog, key, shipped, rules, quantities)
            first = out.entry(first, key, original, row)
        }
        file?.entries?.forEach { (key, entry) ->
            if (key in catalog.strings || key in catalog.plurals) return@forEach
            val problem = checked.skipped[key]?.problem ?: "This version of CallShield has no string with this key"
            first = out.entry(first, key, entry.original, Row(entry.translation, STATUS_UNUSED, problem = problem))
        }
        out.append("\n  }\n}\n")
        return out.toString()
    }

    /** Plural categories the target language uses, in CLDR order; every one when the language isn't known yet. */
    private fun quantitiesFor(target: Locale?): List<String> {
        val keywords = target?.let { PluralRules.forLocale(it).keywords } ?: LanguageFileReader.QUANTITIES.toSet()
        return LanguageFileReader.QUANTITIES.filter { it in keywords || it == "other" }
    }

    private fun fileRow(
        checked: CheckedFile,
        key: String,
        plural: Boolean,
        quantities: List<String>,
    ): Row? {
        val entry = checked.file.entries[key] ?: return null
        // A translation of the wrong kind stays as written, so nothing the translator wrote is lost.
        val translation =
            when (val text = entry.translation) {
                is FileText.Forms -> if (plural) withForms(text.forms, quantities) else text
                is FileText.Single -> text
            }
        val skip = checked.skipped[key]
        return when {
            skip != null -> Row(translation, STATUS_NEEDS_FIX, problem = skip.problem)
            key in checked.outdated -> Row(translation, STATUS_OUTDATED, previous = entry.original)
            else -> Row(translation)
        }
    }

    private fun shippedRow(
        catalog: BaseCatalog,
        key: String,
        shipped: Resources?,
        rules: PluralRules?,
        quantities: List<String>,
    ): Row {
        val base = catalog.strings[key]
        if (base != null) {
            val text = shipped?.getString(base.id)?.takeIf { it != base.english }
            return if (text != null) Row(FileText.Single(text)) else Row(FileText.Single(""), STATUS_MISSING)
        }
        val plural = catalog.plurals.getValue(key)
        val forms =
            if (shipped != null && rules != null) {
                quantities.associateWith { quantity ->
                    PLURAL_SAMPLES.firstOrNull { rules.select(it.toDouble()) == quantity }?.let { shipped.getQuantityText(plural.id, it).toString() }.orEmpty()
                }
            } else {
                emptyMap()
            }
        val translated = forms.values.any { it.isNotEmpty() && it !in plural.english.values }
        return if (translated) Row(FileText.Forms(forms)) else Row(withForms(emptyMap(), quantities), STATUS_MISSING)
    }

    // The target's forms, empty where not written yet; forms the translator added for other categories stay.
    private fun withForms(
        existing: Map<String, String>,
        quantities: List<String>,
    ): FileText.Forms =
        FileText.Forms(
            LanguageFileReader.QUANTITIES
                .filter { it in existing || it in quantities }
                .associateWith { existing[it].orEmpty() },
        )

    private fun StringBuilder.entry(
        first: Boolean,
        key: String,
        original: FileText?,
        row: Row,
    ): Boolean {
        append(if (first) "\n" else ",\n")
        key(2, key).append("{\n")
        if (original != null) {
            key(3, "original").value(original, 3).append(",\n")
        }
        key(3, "translation").value(row.translation, 3)
        row.status?.let { append(",\n").key(3, "status").string(it) }
        row.previous?.let { append(",\n").key(3, "previous_original").value(it, 3) }
        row.problem?.let { append(",\n").key(3, "problem").string(it) }
        append('\n')
        indent(2).append('}')
        return false
    }

    private fun StringBuilder.value(
        text: FileText,
        level: Int,
    ): StringBuilder {
        when (text) {
            is FileText.Single -> {
                string(text.text)
            }

            is FileText.Forms -> {
                append('{')
                text.forms.entries.forEachIndexed { index, (quantity, form) ->
                    append(if (index == 0) "\n" else ",\n")
                    key(level + 1, quantity).string(form)
                }
                append('\n')
                indent(level).append('}')
            }
        }
        return this
    }

    private fun StringBuilder.key(
        level: Int,
        key: String,
    ): StringBuilder = indent(level).string(key).append(": ")

    private fun StringBuilder.indent(level: Int): StringBuilder = append("  ".repeat(level))

    /** [text] as a JSON string. Control characters, line and paragraph separators and lone surrogates are escaped. */
    private fun StringBuilder.string(text: String): StringBuilder {
        append('"')
        for (index in text.indices) {
            val c = text[index]
            when {
                c == '"' -> append('\\').append('"')
                c == '\\' -> append('\\').append('\\')
                c == '\n' -> append('\\').append('n')
                c == '\r' -> append('\\').append('r')
                c == '\t' -> append('\\').append('t')
                needsEscape(text, index) -> append('\\').append('u').append(c.code.toString(16).padStart(HEX_DIGITS, '0'))
                else -> append(c)
            }
        }
        return append('"')
    }

    private fun needsEscape(
        text: String,
        index: Int,
    ): Boolean {
        val c = text[index]
        return when {
            c.code < 0x20 || c.code in 0x7F..0x9F || c.code == LINE_SEPARATOR || c.code == PARAGRAPH_SEPARATOR -> true
            c.isHighSurrogate() -> text.getOrNull(index + 1)?.isLowSurrogate() != true
            c.isLowSurrogate() -> text.getOrNull(index - 1)?.isHighSurrogate() != true
            else -> false
        }
    }
}
