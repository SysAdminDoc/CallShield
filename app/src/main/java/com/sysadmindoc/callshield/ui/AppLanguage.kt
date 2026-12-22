package com.sysadmindoc.callshield.ui

import android.app.Activity
import android.app.LocaleManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.sysadmindoc.callshield.BuildConfig
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.i18n.LanguageFiles
import com.sysadmindoc.callshield.i18n.LanguageTable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

data class AppLanguageOption(
    val languageTag: String,
    @param:StringRes val labelRes: Int,
)

object AppLanguage {
    const val SYSTEM_DEFAULT_TAG = ""
    const val ENGLISH_TAG = "en"
    const val CHINESE_SIMPLIFIED_TAG = "zh-CN"
    const val PORTUGUESE_BRAZIL_TAG = "pt-BR"
    const val SPANISH_TAG = "es"
    const val TURKISH_TAG = "tr"
    const val FRENCH_TAG = "fr"
    const val ACCENTED_PSEUDO_TAG = "en-XA"
    const val RTL_PSEUDO_TAG = "ar-XB"

    fun options(includePseudoLocales: Boolean = BuildConfig.DEBUG): List<AppLanguageOption> =
        buildList {
            add(AppLanguageOption(SYSTEM_DEFAULT_TAG, R.string.settings_language_system_default))
            add(AppLanguageOption(ENGLISH_TAG, R.string.settings_language_english))
            add(AppLanguageOption(CHINESE_SIMPLIFIED_TAG, R.string.settings_language_chinese_simplified))
            add(AppLanguageOption(PORTUGUESE_BRAZIL_TAG, R.string.settings_language_portuguese_brazil))
            add(AppLanguageOption(SPANISH_TAG, R.string.settings_language_spanish))
            add(AppLanguageOption(TURKISH_TAG, R.string.settings_language_turkish))
            add(AppLanguageOption(FRENCH_TAG, R.string.settings_language_french))
            if (includePseudoLocales) {
                add(AppLanguageOption(ACCENTED_PSEUDO_TAG, R.string.settings_language_pseudo_accented))
                add(AppLanguageOption(RTL_PSEUDO_TAG, R.string.settings_language_pseudo_rtl))
            }
        }

    /** The app language's option tag; [extraTag] is an installed language file's language, kept as is. */
    fun currentLanguageTag(extraTag: String? = null): String = normalizeLanguageTag(AppCompatDelegate.getApplicationLocales().toLanguageTags().substringBefore(','), extraTag)

    fun selectLanguage(
        languageTag: String,
        extraTag: String? = null,
    ) {
        val normalized = normalizeLanguageTag(languageTag, extraTag)
        val locales =
            if (normalized.isEmpty()) {
                LocaleListCompat.getEmptyLocaleList()
            } else {
                LocaleListCompat.forLanguageTags(normalized)
            }
        AppCompatDelegate.setApplicationLocales(locales)
    }

    /**
     * After an import or Undo: shows the file, switching the app language to
     * [languageTag] when it isn't showing.
     *
     * Language files (issue #53) and the app language. A file is text for one
     * language, so it shows only while Android resolves the app's text in that
     * language (LanguageTable.appliesTo): plural rules, number and date formats
     * and text direction then match its words, where a Russian file over a
     * German app language would count in German. Android's own per-app picker
     * lists only locales_config.xml, the languages the app ships, and can't
     * offer a file's. So the app moves the language itself: an import whose
     * language isn't showing switches the app language to the file's, the
     * in-app picker lists the file's language beside the shipped ones, and
     * removing the file goes back to the language from before the import.
     * Picking another language keeps the file installed for when its language
     * is picked again, and a file for a shipped language (better zh-CN
     * wording, say) needs no switch while that language shows.
     */
    suspend fun showLanguageFile(
        activity: Activity,
        languageTag: String,
    ) {
        val shown = LanguageFiles.shownLocale(activity.resources.configuration)
        if (shown != null && LanguageTable.matches(Locale.forLanguageTag(languageTag), shown)) {
            activity.recreate()
            return
        }
        val current = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        withContext(Dispatchers.IO) { LanguageFiles.rememberPreviousLanguage(activity, current, languageTag) }
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(languageTag))
    }

    /**
     * After removing a file for [languageTag]: back to the language from
     * before its import while the app language is still the file's (the
     * system default when none was kept); otherwise the screen redraws in the
     * language it has.
     */
    suspend fun leaveLanguageFile(
        activity: Activity,
        languageTag: String,
    ) {
        val current = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        val previous = withContext(Dispatchers.IO) { LanguageFiles.takePreviousLanguage(activity, current) }
        val back = previous ?: SYSTEM_DEFAULT_TAG.takeIf { current.substringBefore(',').equals(languageTag, ignoreCase = true) }
        if (back == null) {
            activity.recreate()
        } else {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(back))
        }
    }

    /**
     * AppCompat copies its own saved language into Android once per install, from the
     * first activity's attachBaseContext. That copy runs before the activity registers,
     * so it reads Android's per-app language as empty and writes its own (empty) record
     * over a language picked in Android's settings or restored from a backup before the
     * app was ever opened. Marking the copy done when Android already holds a language
     * keeps it; with none set, the copy still runs and moves a pre-Android 13 choice over.
     * Call before super.attachBaseContext in every AppCompatActivity.
     */
    fun keepSystemChosenLanguage(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val copyDone = ComponentName(context, APPCOMPAT_LOCALE_COPY_MARKER)
        val packageManager = context.packageManager
        if (packageManager.getComponentEnabledSetting(copyDone) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) return
        val chosen = context.getSystemService(LocaleManager::class.java)?.applicationLocales ?: return
        if (chosen.isEmpty) return
        packageManager.setComponentEnabledSetting(
            copyDone,
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP,
        )
    }

    // AppCompatDelegate.APP_LOCALES_META_DATA_HOLDER_SERVICE_NAME, which is package-private.
    private const val APPCOMPAT_LOCALE_COPY_MARKER = "androidx.appcompat.app.AppLocalesMetadataHolderService"

    internal fun normalizeLanguageTag(
        languageTag: String,
        extraTag: String? = null,
    ): String {
        val tag = languageTag.trim()
        return when {
            // Checked first, so a file for es-MX isn't read as the shipped Spanish.
            !extraTag.isNullOrEmpty() && tag.equals(extraTag, ignoreCase = true) -> extraTag

            tag == ENGLISH_TAG -> ENGLISH_TAG

            tag == CHINESE_SIMPLIFIED_TAG -> CHINESE_SIMPLIFIED_TAG

            tag == PORTUGUESE_BRAZIL_TAG -> PORTUGUESE_BRAZIL_TAG

            // values-es has no region, so Android's own picker can hand back es-MX.
            tag == SPANISH_TAG || tag.startsWith("$SPANISH_TAG-") -> SPANISH_TAG

            tag == TURKISH_TAG || tag.startsWith("$TURKISH_TAG-") -> TURKISH_TAG

            // values-fr has no region either: fr-FR, fr-CI, fr-CA...
            tag == FRENCH_TAG || tag.startsWith("$FRENCH_TAG-") -> FRENCH_TAG

            tag == ACCENTED_PSEUDO_TAG -> ACCENTED_PSEUDO_TAG

            tag == RTL_PSEUDO_TAG -> RTL_PSEUDO_TAG

            else -> SYSTEM_DEFAULT_TAG
        }
    }
}
