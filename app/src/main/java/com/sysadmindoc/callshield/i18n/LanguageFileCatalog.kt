package com.sysadmindoc.callshield.i18n

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import com.sysadmindoc.callshield.R
import java.lang.reflect.Modifier
import java.util.Locale

/** The app's own English text a language file is checked against, by resource name. */
internal class BaseCatalog(
    val strings: Map<String, BaseString>,
    val plurals: Map<String, BasePlural>,
) {
    class BaseString(
        val id: Int,
        val english: String,
    )

    class BasePlural(
        val id: Int,
        /** "one" and "other", the forms English has. */
        val english: Map<String, String>,
    )

    /** Strings and plurals a file can translate, the 100% of its coverage. */
    val size: Int get() = strings.size + plurals.size
}

internal object LanguageFileCatalog {
    /**
     * Never translated: every other language's own name in the picker, the
     * GitHub report form (the maintainer reads it), the language file
     * template's instructions, the dot that joins a number's place and
     * carrier, and the QA build's label. Kept equal to the
     * translatable="false" resources by LanguageFileCatalogTest, since Android
     * can't tell at runtime.
     */
    val ENGLISH_ONLY: Set<String> =
        setOf(
            "caller_place_and_carrier",
            "settings_language_chinese_simplified",
            "settings_language_portuguese_brazil",
            "settings_language_spanish",
            "settings_language_turkish",
            "detail_report_issue_title",
            "detail_report_issue_type",
            "detail_report_issue_seen",
            "detail_report_issue_unseen",
            "settings_language_file_template_instructions",
            "qa_app_name",
        )

    /**
     * Every string and plural in R, which holds only this module's resources
     * (android.nonTransitiveRClass), so library text never shows up as
     * translatable. proguard-rules.pro keeps R$string and R$plurals by name
     * for release builds.
     */
    fun build(context: Context): BaseCatalog {
        val english = englishResources(context)
        val strings = sortedMapOf<String, BaseCatalog.BaseString>()
        for ((name, id) in resourceIds(R.string::class.java)) {
            val text = lookUp { english.getString(id) } ?: continue
            strings[name] = BaseCatalog.BaseString(id, text)
        }
        val plurals = sortedMapOf<String, BaseCatalog.BasePlural>()
        for ((name, id) in resourceIds(R.plurals::class.java)) {
            val one = lookUp { english.getQuantityText(id, 1).toString() } ?: continue
            val other = lookUp { english.getQuantityText(id, 2).toString() } ?: continue
            plurals[name] = BaseCatalog.BasePlural(id, linkedMapOf("one" to one, "other" to other))
        }
        return BaseCatalog(strings, plurals)
    }

    /** [context]'s resources showing the default values/ text. */
    fun englishResources(context: Context): Resources = resourcesFor(context, Locale.ENGLISH)

    fun resourcesFor(
        context: Context,
        locale: Locale,
    ): Resources {
        val configuration = Configuration(context.resources.configuration).apply { setLocale(locale) }
        return context.createConfigurationContext(configuration).resources
    }

    private fun resourceIds(holder: Class<*>): List<Pair<String, Int>> =
        holder.fields
            .filter { Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType && it.name !in ENGLISH_ONLY }
            .map { it.name to it.getInt(null) }

    private inline fun lookUp(read: () -> String): String? =
        try {
            read()
        } catch (_: Resources.NotFoundException) {
            null
        }
}
