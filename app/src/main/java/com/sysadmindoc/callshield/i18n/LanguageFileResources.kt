package com.sysadmindoc.callshield.i18n

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.icu.text.PluralRules
import android.text.TextUtils
import java.util.IllegalFormatException
import java.util.Locale

/**
 * [base] with a language file's text over its strings and plurals. Everything
 * else (drawables, dimensions, themes, string arrays) comes from the same
 * AssetManager and configuration, so it reads the same. The same pattern as
 * the Restring and Crowdin SDKs: Android has no public hook to add string
 * values at runtime, and ResourcesLoader can't add one without compiling a
 * resource table.
 *
 * Text that can't be formatted with the arguments a caller passes falls back
 * to the app's own text instead of throwing; LanguageFileCheck already
 * refuses specifiers that differ from the English.
 */
@Suppress("DEPRECATION") // Resources(AssetManager, DisplayMetrics, Configuration) is the only way to subclass it.
internal class LanguageFileResources(
    val base: Resources,
    val table: LanguageTable,
    /** The language the text shows in, for plural rules and number formats (LanguageFiles.shownLocale). */
    private val shownLocale: Locale,
) : Resources(base.assets, base.displayMetrics, configurationWithDirection(base.configuration, shownLocale)) {
    private val pluralRules: PluralRules = PluralRules.forLocale(shownLocale)

    override fun getText(id: Int): CharSequence = table.string(id) ?: base.getText(id)

    override fun getText(
        id: Int,
        def: CharSequence?,
    ): CharSequence? = table.string(id) ?: base.getText(id, def)

    override fun getString(id: Int): String = table.string(id) ?: base.getString(id)

    override fun getString(
        id: Int,
        vararg formatArgs: Any?,
    ): String = table.string(id)?.let { format(it, *formatArgs) } ?: base.getString(id, *formatArgs)

    override fun getQuantityText(
        id: Int,
        quantity: Int,
    ): CharSequence = pluralText(id, quantity) ?: base.getQuantityText(id, quantity)

    override fun getQuantityString(
        id: Int,
        quantity: Int,
    ): String = pluralText(id, quantity) ?: base.getQuantityString(id, quantity)

    override fun getQuantityString(
        id: Int,
        quantity: Int,
        vararg formatArgs: Any?,
    ): String = pluralText(id, quantity)?.let { format(it, *formatArgs) } ?: base.getQuantityString(id, quantity, *formatArgs)

    // The file format has no arrays, and the app ships none; these stay the app's.
    override fun getStringArray(id: Int): Array<String> = base.getStringArray(id)

    override fun getTextArray(id: Int): Array<CharSequence> = base.getTextArray(id)

    private fun pluralText(
        id: Int,
        quantity: Int,
    ): String? {
        val forms = table.plural(id) ?: return null
        return forms[pluralRules.select(quantity.toDouble())] ?: forms["other"]
    }

    private fun format(
        text: String,
        vararg args: Any?,
    ): String? =
        try {
            String.format(shownLocale, text, *args)
        } catch (_: IllegalFormatException) {
            null
        }
}

/**
 * One component's wrapped resources, rebuilt when the file or the
 * configuration changes. Each Activity, Service and the Application keeps one
 * and returns [wrap] from getResources().
 */
internal class LanguageFileResourcesSlot {
    /** The answer for one base, file and configuration, refusals included: the per-app language is a binder call. */
    private class Decision(
        val base: Resources,
        val table: LanguageTable,
        val configuration: Configuration,
        val resources: Resources,
    )

    @Volatile
    private var decided: Decision? = null

    fun wrap(base: Resources): Resources {
        val table = LanguageFiles.activeTable() ?: return base
        val last = decided
        if (last != null && last.base === base && last.table === table && last.configuration == base.configuration) {
            return last.resources
        }
        val configuration = Configuration(base.configuration)
        val shown = LanguageFiles.shownLocale(configuration)
        val resources = if (shown != null && table.showsFor(shown)) LanguageFileResources(base, table, shown) else base
        decided = Decision(base, table, configuration, resources)
        return resources
    }
}

/** A context whose resources carry the language file, for contexts no component owns. */
internal class LanguageFileContext(
    base: Context,
) : ContextWrapper(base) {
    private val slot = LanguageFileResourcesSlot()

    override fun getResources(): Resources = slot.wrap(super.getResources())
}

private fun configurationWithDirection(
    base: Configuration,
    shownLocale: Locale,
): Configuration {
    val desired = TextUtils.getLayoutDirectionFromLocale(shownLocale)
    if (desired == base.layoutDirection) return base
    return Configuration(base).apply { setLayoutDirection(shownLocale) }
}
