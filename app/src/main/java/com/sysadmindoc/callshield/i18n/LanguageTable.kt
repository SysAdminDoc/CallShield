package com.sysadmindoc.callshield.i18n

import android.content.res.Configuration
import java.util.Locale

/**
 * A checked language file's text by resource id, the form text lookups read.
 * Built once per import or process start; a lookup is one HashMap get.
 */
class LanguageTable internal constructor(
    val languageTag: String,
    val languageName: String,
    /** Strings and plurals the file translates, and how many the app has. */
    val applied: Int,
    val total: Int,
    internal val checked: CheckedFile,
    private val strings: HashMap<Int, String>,
    private val plurals: HashMap<Int, Map<String, String>>,
) {
    val locale: Locale = Locale.forLanguageTag(languageTag)

    internal fun string(id: Int): String? = strings[id]

    internal fun plural(id: Int): Map<String, String>? = plurals[id]

    /**
     * The file shows only where Android resolves the app's text in its
     * language, so plural rules, number formats and layout direction match the
     * text. LanguageFiles switches the app language to the file's on import.
     */
    fun appliesTo(configuration: Configuration): Boolean = showsFor(LanguageFiles.shownLocale(configuration))

    internal fun showsFor(shown: Locale?): Boolean = shown != null && matches(locale, shown)

    fun info(): LanguageFileInfo = LanguageFileInfo(languageTag, languageName, applied, total)

    companion object {
        /**
         * Same language, and the same region and script where both name one:
         * a "ru" file shows for ru-RU and ru-KZ, a "pt-BR" file not for pt-PT.
         */
        fun matches(
            file: Locale,
            shown: Locale,
        ): Boolean {
            if (canonicalLanguage(file.language) != canonicalLanguage(shown.language)) return false
            if (file.country.isNotEmpty() && shown.country.isNotEmpty() && file.country != shown.country) return false
            return file.script.isEmpty() || shown.script.isEmpty() || file.script == shown.script
        }

        // Java and older Android still hand out the withdrawn codes for these three.
        private fun canonicalLanguage(language: String): String =
            when (language) {
                "iw" -> "he"
                "in" -> "id"
                "ji" -> "yi"
                else -> language
            }

        internal fun build(
            checked: CheckedFile,
            catalog: BaseCatalog,
        ): LanguageTable {
            val strings = HashMap<Int, String>(checked.strings.size * 2)
            checked.strings.forEach { (key, text) -> catalog.strings[key]?.let { strings[it.id] = text } }
            val plurals = HashMap<Int, Map<String, String>>(checked.plurals.size * 2)
            checked.plurals.forEach { (key, forms) -> catalog.plurals[key]?.let { plurals[it.id] = forms } }
            return LanguageTable(
                languageTag = checked.file.languageTag,
                languageName = checked.file.languageName,
                applied = checked.applied,
                total = catalog.size,
                checked = checked,
                strings = strings,
                plurals = plurals,
            )
        }
    }
}
