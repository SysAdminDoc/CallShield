package com.sysadmindoc.callshield.i18n

import java.util.Locale

/** Why a file's entry isn't shown. */
enum class SkipReason {
    /** No string by that name in this version of the app. */
    UNKNOWN_KEY,

    /** A string that stays English on every phone (translatable="false"). */
    ENGLISH_ONLY,

    /** A plural where the app has a plain string, or the other way around. */
    WRONG_KIND,

    /** Control characters, or longer than the reader allows. */
    BAD_TEXT,

    /** Its format specifiers aren't the English text's, or Java can't format it. */
    PLACEHOLDERS,

    /** A plural without every form its language needs. */
    PLURAL_FORMS,

    /** The entry isn't in the file format's shape. */
    MALFORMED,
}

/** A file checked against the app's English text: what shows and what was skipped. */
internal class CheckedFile(
    val file: LanguageFile,
    val strings: Map<String, String>,
    val plurals: Map<String, Map<String, String>>,
    /** Every skipped key and why, in file order. */
    val skipped: Map<String, Skip>,
    /** Accepted keys whose "original" isn't the app's English any more. */
    val outdated: Set<String>,
) {
    class Skip(
        val reason: SkipReason,
        val problem: String,
    )

    val applied: Int get() = strings.size + plurals.size

    fun skippedByReason(): Map<SkipReason, List<String>> =
        skipped.entries
            .groupBy({ it.value.reason }, { it.key })
            .toSortedMap()
}

/**
 * The rules scripts/check_translations.py holds a translation in the repo to,
 * applied per key: same format specifiers as the English (plural forms against
 * the English form of the same quantity, else "other"), every plural form the
 * language needs, nothing marked English-only. One more the script can't see:
 * the text has to format with arguments like the English text's, since
 * String.format throws on a flag or precision its conversion doesn't take.
 */
internal object LanguageFileCheck {
    // REQUIRED_PLURAL_QUANTITIES in check_translations.py.
    private val REQUIRED_PLURAL_QUANTITIES =
        mapOf(
            "en" to setOf("one", "other"),
            "de" to setOf("one", "other"),
            "es" to setOf("one", "other"),
            "fr" to setOf("one", "other"),
            "it" to setOf("one", "other"),
            "nl" to setOf("one", "other"),
            "pt" to setOf("one", "other"),
            "ru" to setOf("one", "few", "many", "other"),
            "pl" to setOf("one", "few", "many", "other"),
            "ar" to setOf("zero", "one", "two", "few", "many", "other"),
            "tr" to setOf("one", "other"),
        )
    private val DEFAULT_PLURAL_QUANTITIES = setOf("other")

    fun requiredQuantities(languageTag: String): Set<String> = REQUIRED_PLURAL_QUANTITIES[languageTag.substringBefore('-').lowercase(Locale.ROOT)] ?: DEFAULT_PLURAL_QUANTITIES

    fun check(
        file: LanguageFile,
        catalog: BaseCatalog,
    ): CheckedFile {
        val locale = Locale.forLanguageTag(file.languageTag)
        val required = requiredQuantities(file.languageTag)
        val strings = LinkedHashMap<String, String>()
        val plurals = LinkedHashMap<String, Map<String, String>>()
        val skipped = LinkedHashMap<String, CheckedFile.Skip>()
        val outdated = mutableSetOf<String>()
        for ((key, entry) in file.entries) {
            val base = catalog.strings[key]
            val basePlural = catalog.plurals[key]
            val skip =
                when {
                    key in LanguageFileCatalog.ENGLISH_ONLY -> CheckedFile.Skip(SkipReason.ENGLISH_ONLY, "Always shown in English")
                    base != null -> checkString(entry.translation, base.english, locale)
                    basePlural != null -> checkPlural(entry.translation, basePlural.english, required, locale)
                    else -> CheckedFile.Skip(SkipReason.UNKNOWN_KEY, "This version of CallShield has no string with this key")
                }
            if (skip != null) {
                skipped[key] = skip
                continue
            }
            val translation = entry.translation
            if (translation is FileText.Single && base != null) strings[key] = translation.text
            if (translation is FileText.Forms && basePlural != null) {
                plurals[key] = translation.forms.filterValues { it.isNotBlank() }
            }
            if (isOutdated(entry.original, base?.english, basePlural?.english)) outdated += key
        }
        file.malformed.forEach { skipped[it] = CheckedFile.Skip(SkipReason.MALFORMED, "Not a translation entry this file format allows") }
        return CheckedFile(file, strings, plurals, skipped, outdated)
    }

    private fun checkString(
        translation: FileText,
        english: String,
        locale: Locale,
    ): CheckedFile.Skip? =
        when (translation) {
            is FileText.Single -> badText(translation.text) ?: placeholders(translation.text, english, locale)
            is FileText.Forms -> CheckedFile.Skip(SkipReason.WRONG_KIND, "The English is one string, not plural forms")
        }

    private fun checkPlural(
        translation: FileText,
        english: Map<String, String>,
        required: Set<String>,
        locale: Locale,
    ): CheckedFile.Skip? {
        if (translation !is FileText.Forms) {
            return CheckedFile.Skip(SkipReason.WRONG_KIND, "The English is plural forms, not one string")
        }
        val forms = translation.forms.filterValues { it.isNotBlank() }
        val missing = required - forms.keys
        if (missing.isNotEmpty()) {
            return CheckedFile.Skip(SkipReason.PLURAL_FORMS, "Missing plural forms: ${missing.sorted().joinToString()}")
        }
        return forms.entries.firstNotNullOfOrNull { (quantity, text) ->
            val base = english[quantity] ?: english.getValue("other")
            badText(text) ?: placeholders(text, base, locale)?.let { CheckedFile.Skip(it.reason, "[$quantity] ${it.problem}") }
        }
    }

    private fun badText(text: String): CheckedFile.Skip? =
        when {
            text.length > LanguageFileReader.MAX_TEXT_CHARS -> CheckedFile.Skip(SkipReason.BAD_TEXT, "Longer than ${LanguageFileReader.MAX_TEXT_CHARS} characters")
            text.any { (it.code < 0x20 && it != '\n' && it != '\t') || it.code in 0x7F..0x9F } -> CheckedFile.Skip(SkipReason.BAD_TEXT, "Holds a control character")
            else -> null
        }

    private fun placeholders(
        text: String,
        english: String,
        locale: Locale,
    ): CheckedFile.Skip? {
        val want = FormatSpecifiers.of(english)
        val got = FormatSpecifiers.of(text)
        return when {
            want != got -> CheckedFile.Skip(SkipReason.PLACEHOLDERS, "Placeholders differ: the English has $want, this has $got")
            !FormatSpecifiers.formatsLike(text, english, locale) -> CheckedFile.Skip(SkipReason.PLACEHOLDERS, "A placeholder's flags or precision don't work with its type")
            else -> null
        }
    }

    private fun isOutdated(
        original: FileText?,
        english: String?,
        englishForms: Map<String, String>?,
    ): Boolean =
        when (original) {
            is FileText.Single -> english != null && original.text != english
            is FileText.Forms -> englishForms != null && original.forms.any { (quantity, text) -> (englishForms[quantity] ?: englishForms["other"]) != text }
            null -> false
        }
}
