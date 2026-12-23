package com.sysadmindoc.callshield.i18n

import android.app.LocaleManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.text.TextUtils
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.sysadmindoc.callshield.BuildConfig
import com.sysadmindoc.callshield.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Locale

/** What an import did: applied and skipped keys, or why the whole file was refused. */
class ImportReport(
    val languageTag: String?,
    val languageName: String?,
    val applied: Int,
    /** Skipped keys by reason, in file order. */
    val skipped: Map<SkipReason, List<String>>,
    /** Set when the file was refused before any entry was read. */
    val problem: LanguageFileException.Problem?,
) {
    /** False for a refused file and for one with no usable entry; the installed file stays then. */
    val imported: Boolean get() = problem == null && applied > 0
}

class LanguageFileInfo(
    val languageTag: String,
    val languageName: String,
    val applied: Int,
    val total: Int,
) {
    /** Share of the app's strings and plurals the file translates, rounded down. */
    val coverage: Int get() = if (total == 0) 0 else applied * 100 / total
}

/** A removed file, held for the Undo snackbar. */
class RemovedLanguageFile internal constructor(
    internal val bytes: ByteArray,
    val languageTag: String,
    internal val removedAt: Long,
)

/**
 * A user-imported JSON language file (GitHub issue #53): the app's strings and
 * plurals in a language it doesn't ship, or better wording for one it does,
 * without a release. AppManagerNG's file format, so one file and one set of
 * tools work for both apps (docs/TRANSLATING.md).
 *
 * The file is checked against this version's English on every load, never
 * trusted from an earlier check, so an app update that changes a string's
 * placeholders can't make the old translation throw. Text reaches the screen
 * through [LanguageFileResources]: CallShieldApp, MainActivity,
 * PostCallActivity and the services that build text from their own context
 * return it from getResources(). Broadcast receivers build text from
 * applicationContext, which is CallShieldApp, and the widget wraps its
 * locale context with [wrap].
 *
 * Storage is files/language_file/, which backup_rules.xml and
 * data_extraction_rules.xml back up beside the DataStore settings: the theme
 * is backed up there, and Android 13 and later back up the app language, so
 * a restored phone would otherwise come back in a language it has no text
 * for. It's text only, checked again when it loads.
 */
object LanguageFiles {
    private const val TAG = "LanguageFiles"
    private const val DIRECTORY = "language_file"
    private const val ACTIVE_FILE = "active.json"
    private const val PREVIOUS_LANGUAGE_FILE = "previous_language"
    private const val EXPORT_DIRECTORY = "exports"
    private const val EXPORT_PREFIX = "callshield-language-"
    private const val TEMPLATE_SUFFIX = "-template.json"
    private const val READ_BUFFER_BYTES = 64 * 1024
    private const val ZIP_HEADER_BYTES = 4
    private const val LOCKED_RETRY_MS = 5_000L

    /** How long a removal can be undone: as long as a restore's Undo, so a screen reader reaches it. */
    const val UNDO_WINDOW_MS = 30_000L

    private class Loaded(
        val table: LanguageTable?,
    )

    private val lock = Any()

    // The Application's own base context, never a wrapper whose resources come back here.
    @Volatile
    private var appContext: Context? = null

    // Null until the stored file has been looked for; the table is null when there's none.
    @Volatile
    private var loaded: Loaded? = null

    @Volatile
    private var cachedCatalog: BaseCatalog? = null

    @Volatile
    private var lockedUntil = 0L

    @Volatile
    private var loadingThread: Thread? = null

    private val infoState = MutableStateFlow<LanguageFileInfo?>(null)
    private val reportState = MutableStateFlow<ImportReport?>(null)
    private val undoState = MutableStateFlow<RemovedLanguageFile?>(null)

    /** The installed file, or null. Filled in once the file has loaded. */
    val info: StateFlow<LanguageFileInfo?> = infoState.asStateFlow()

    /** The last import's summary until the user closes it; outlives the activity an import recreates. */
    val report: StateFlow<ImportReport?> = reportState.asStateFlow()

    /** The file just removed, while its removal can be undone. */
    val undo: StateFlow<RemovedLanguageFile?> = undoState.asStateFlow()

    /** Called first in CallShieldApp.onCreate; loads a stored file off the main thread. */
    fun install(context: Context) {
        if (appContext != null) return
        val application = context.applicationContext ?: context
        appContext = (application as? ContextWrapper)?.baseContext ?: application
        val loader = Thread({ activeTable() }, "language-file-load")
        loader.isDaemon = true
        loader.priority = Thread.MIN_PRIORITY
        loader.start()
    }

    /**
     * The installed file's text, or null when there is none, it hasn't been
     * installed yet, or the user hasn't unlocked the phone since boot (the
     * file is in credential-encrypted storage). Cheap after the first call.
     */
    fun activeTable(): LanguageTable? {
        loaded?.let { return it.table }
        val context = appContext ?: return null
        if (loadingThread === Thread.currentThread() || SystemClock.elapsedRealtime() < lockedUntil) return null
        return synchronized(lock) {
            val current = loaded
            if (current != null) current.table else loadLocked(context)
        }
    }

    /**
     * The language the app's text is meant to be in: the per-app language
     * when one is picked, else [configuration]'s first locale. Resources moves
     * the closest language the app ships to the front of the list whenever it
     * has more than one, so with a per-app language only a file has text for
     * (Esperanto, say) the first locale is en-US, never the file's.
     */
    fun shownLocale(configuration: Configuration): Locale? = requestedLocale() ?: configuration.locales.takeIf { it.size() > 0 }?.get(0)

    // AppCompat keeps the choice below API 33; it reads empty until an AppCompat activity has started.
    private fun requestedLocale(): Locale? {
        val locales =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val manager = appContext?.getSystemService(LocaleManager::class.java) ?: return null
                LocaleListCompat.wrap(manager.applicationLocales)
            } else {
                AppCompatDelegate.getApplicationLocales()
            }
        return if (locales.isEmpty) null else locales[0]
    }

    // Under lock, with nothing loaded yet.
    private fun loadLocked(context: Context): LanguageTable? {
        if (context.getSystemService(UserManager::class.java)?.isUserUnlocked == false) {
            lockedUntil = SystemClock.elapsedRealtime() + LOCKED_RETRY_MS
            return null
        }
        loadingThread = Thread.currentThread()
        val table =
            try {
                loadStored(context)
            } catch (e: Exception) {
                // A file that can't load shows the app's own text; Remove and Import still work.
                Log.w(TAG, "Couldn't load the language file", e)
                null
            } finally {
                loadingThread = null
            }
        publish(table)
        return table
    }

    /** [context] with the language file over its text. */
    fun wrap(context: Context): Context = LanguageFileContext(context)

    /**
     * Returns a copy of [configuration] carrying the active language file's
     * script direction when Android fell back to a shipped LTR locale (such as
     * `en-US` for an unshipped Persian `fa` file). Returns null when no file
     * applies or the direction already matches, leaving shipped languages and
     * LTR files untouched.
     */
    internal fun configurationWithFileLayoutDirection(configuration: Configuration): Configuration? {
        val table = activeTable() ?: return null
        val shown = shownLocale(configuration) ?: return null
        if (!table.showsFor(shown)) return null
        val desired = TextUtils.getLayoutDirectionFromLocale(shown)
        if (desired == configuration.layoutDirection) return null
        return Configuration(configuration).apply { setLayoutDirection(shown) }
    }

    /**
     * Wraps an Activity's base context with the active language file's layout
     * direction when Android kept LTR for an unshipped RTL per-app language.
     * Shipped languages and matching directions return [newBase] unchanged.
     */
    fun wrapActivityBaseContext(newBase: Context): Context {
        val overrideConfig = configurationWithFileLayoutDirection(newBase.resources.configuration) ?: return newBase
        return newBase.createConfigurationContext(overrideConfig)
    }

    /** Imports the document at [uri] and keeps its summary in [report] for the UI. */
    suspend fun import(
        context: Context,
        uri: Uri,
    ): ImportReport =
        withContext(Dispatchers.IO) {
            val report =
                try {
                    val bytes = readDocument(context, uri)
                    importBytes(context, bytes)
                } catch (e: LanguageFileException) {
                    refused(e)
                } catch (e: IOException) {
                    refused(LanguageFileException(LanguageFileException.Problem.READ, "Couldn't read the document", e))
                } catch (e: SecurityException) {
                    refused(LanguageFileException(LanguageFileException.Problem.READ, "No access to the document", e))
                }
            reportState.value = report
            report
        }

    /**
     * Checks [bytes] and, when any entry is usable, stores them in place of
     * the installed file. A refused file leaves the installed one alone. A
     * zip ([LanguageFileArchive]) is read as the JSON file it holds or makes,
     * and that JSON is what's stored.
     */
    fun importBytes(
        context: Context,
        bytes: ByteArray,
    ): ImportReport {
        val base = baseContext(context)
        val json =
            try {
                if (LanguageFileArchive.isZip(bytes)) LanguageFileArchive.languageFileJson(bytes) else bytes
            } catch (e: LanguageFileException) {
                return refused(e)
            }
        val file =
            try {
                LanguageFileReader.read(json)
            } catch (e: LanguageFileException) {
                return refused(e)
            }
        val baseCatalog = catalog(base)
        val checked = LanguageFileCheck.check(file, baseCatalog)
        val report = ImportReport(file.languageTag, file.languageName, checked.applied, checked.skippedByReason(), null)
        if (!report.imported) return report
        synchronized(lock) {
            try {
                writeAtomically(activeFile(base), json)
            } catch (e: IOException) {
                Log.w(TAG, "Couldn't store the language file", e)
                return refused(LanguageFileException(LanguageFileException.Problem.READ, "Couldn't store the file", e))
            }
            undoState.value = null
            publish(LanguageTable.build(checked, baseCatalog))
        }
        return report
    }

    /** Removes the installed file and holds it in [undo]. False when there was none. */
    fun remove(context: Context): Boolean {
        val base = baseContext(context)
        synchronized(lock) {
            val file = activeFile(base)
            if (!file.isFile) return false
            val bytes =
                try {
                    file.readBytes()
                } catch (e: IOException) {
                    Log.w(TAG, "Couldn't read the language file to remove", e)
                    return false
                }
            val tag = activeTable()?.languageTag ?: infoState.value?.languageTag.orEmpty()
            if (!file.delete()) return false
            publish(null)
            undoState.value = RemovedLanguageFile(bytes, tag, SystemClock.elapsedRealtime())
        }
        return true
    }

    /** Puts back the file [remove] took out. False once the undo has lapsed or been used. */
    fun undoRemove(context: Context): Boolean {
        val removed = undoState.value ?: return false
        undoState.value = null
        return importBytes(context, removed.bytes).imported
    }

    /** The removal still undoable, or null once [UNDO_WINDOW_MS] has passed. */
    fun pendingUndo(): RemovedLanguageFile? = undoState.value?.takeIf { SystemClock.elapsedRealtime() - it.removedAt < UNDO_WINDOW_MS }

    fun dismissUndo(removed: RemovedLanguageFile) {
        undoState.compareAndSet(removed, null)
    }

    fun dismissReport() {
        reportState.value = null
    }

    /**
     * A file to translate from: every string and plural with its English, and
     * the installed file's text, or else the text the app shows now when that
     * isn't English. Plural forms follow the target language's CLDR rules.
     */
    fun templateJson(context: Context): String {
        val base = baseContext(context)
        val table = activeTable()
        val target = table?.locale ?: shownNonEnglishLocale(base)
        val english = LanguageFileCatalog.englishResources(base)
        return LanguageFileWriter.template(
            catalog = catalog(base),
            checked = table?.checked,
            target = target,
            languageName = table?.languageName ?: target?.let(::nativeName).orEmpty(),
            shipped = target?.let { LanguageFileCatalog.resourcesFor(base, it) },
            madeWith = "CallShield ${BuildConfig.VERSION_NAME}",
            instructions = english.getString(R.string.settings_language_file_template_instructions),
        )
    }

    /** [templateJson] in the share provider's export directory. */
    fun exportTemplate(context: Context): File {
        val base = baseContext(context)
        val language = activeTable()?.languageTag ?: shownNonEnglishLocale(base)?.toLanguageTag()
        val name = if (language == null) "${EXPORT_PREFIX}template.json" else "$EXPORT_PREFIX$language$TEMPLATE_SUFFIX"
        return writeExport(base, name, templateJson(context).toByteArray(Charsets.UTF_8))
    }

    /** The installed file as it was imported, in the share provider's export directory, or null with none. */
    fun exportActive(context: Context): File? {
        val base = baseContext(context)
        val bytes =
            synchronized(lock) {
                activeFile(base).takeIf { it.isFile }?.readBytes()
            } ?: return null
        val name = activeTable()?.languageTag ?: infoState.value?.languageTag ?: "file"
        return writeExport(base, "$EXPORT_PREFIX$name.json", bytes)
    }

    /**
     * Before an import moves the app language from [current] (AppCompat tags)
     * to [fileLanguage]: keeps [current] to go back to when the file is
     * removed. An import made while an earlier file's language still shows
     * keeps the language from before that one, so removal never lands on a
     * language with no text.
     */
    fun rememberPreviousLanguage(
        context: Context,
        current: String,
        fileLanguage: String,
    ) {
        val file = previousLanguageFile(baseContext(context))
        val stored = readPreviousLanguage(file)
        val previous = stored?.takeIf { it.second.equals(current.substringBefore(','), ignoreCase = true) }?.first ?: current
        try {
            writeAtomically(file, "$previous\n$fileLanguage".toByteArray(Charsets.UTF_8))
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't keep the previous app language", e)
        }
    }

    /**
     * The language [rememberPreviousLanguage] kept, when the app language is
     * still [current], the file's; null otherwise (the user has picked another
     * language since). Read once.
     */
    fun takePreviousLanguage(
        context: Context,
        current: String,
    ): String? {
        val file = previousLanguageFile(baseContext(context))
        val stored = readPreviousLanguage(file) ?: return null
        file.delete()
        return stored.first.takeIf { stored.second.equals(current.substringBefore(','), ignoreCase = true) }
    }

    @VisibleForTesting
    internal fun resetForTest() {
        synchronized(lock) {
            appContext = null
            loaded = null
            cachedCatalog = null
            lockedUntil = 0L
            infoState.value = null
            reportState.value = null
            undoState.value = null
        }
    }

    private fun publish(table: LanguageTable?) {
        loaded = Loaded(table)
        infoState.value = table?.info()
    }

    private fun loadStored(context: Context): LanguageTable? {
        val file = activeFile(context)
        if (!file.isFile) return null
        val baseCatalog = catalog(context)
        val checked = LanguageFileCheck.check(LanguageFileReader.read(file.readBytes()), baseCatalog)
        return if (checked.applied > 0) LanguageTable.build(checked, baseCatalog) else null
    }

    // Built once per process: the app's English doesn't change while it runs.
    private fun catalog(context: Context): BaseCatalog = cachedCatalog ?: LanguageFileCatalog.build(context).also { cachedCatalog = it }

    private fun baseContext(context: Context): Context {
        install(context)
        return appContext ?: context
    }

    private fun refused(e: LanguageFileException): ImportReport = ImportReport(null, null, 0, emptyMap(), e.problem)

    private fun readDocument(
        context: Context,
        uri: Uri,
    ): ByteArray {
        val stream = context.contentResolver.openInputStream(uri) ?: throw IOException("No stream for the document")
        val out = ByteArrayOutputStream()
        // A zip can hold every language and more than its one file for this app,
        // so it gets the archive's own cap. Its first bytes say what it is.
        var archive: Boolean? = null
        var limit = LanguageFileReader.MAX_FILE_BYTES
        stream.use { input ->
            val buffer = ByteArray(READ_BUFFER_BYTES)
            var count = input.read(buffer)
            while (count >= 0 && out.size() <= limit) {
                out.write(buffer, 0, count)
                if (archive == null && out.size() >= ZIP_HEADER_BYTES) {
                    archive = LanguageFileArchive.isZip(out.toByteArray())
                    if (archive == true) limit = LanguageFileArchive.MAX_ARCHIVE_BYTES
                }
                count = input.read(buffer)
            }
        }
        if (out.size() > limit) {
            val problem = if (archive == true) LanguageFileException.Problem.ARCHIVE_SIZE else LanguageFileException.Problem.READ
            throw LanguageFileException(problem, "Larger than $limit bytes")
        }
        return out.toByteArray()
    }

    // Android's language when it isn't English: what a template should start from.
    private fun shownNonEnglishLocale(context: Context): Locale? {
        val candidates = listOf(context.resources.configuration.locales[0], Resources.getSystem().configuration.locales[0])
        return candidates.firstOrNull { it.language.isNotEmpty() && it.language != "en" && LanguageFileReader.normalizeCode(it.toLanguageTag()) != null }
    }

    private fun nativeName(locale: Locale): String = locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }

    private fun directory(context: Context): File = File(context.filesDir, DIRECTORY).apply { mkdirs() }

    private fun activeFile(context: Context): File = File(directory(context), ACTIVE_FILE)

    private fun previousLanguageFile(context: Context): File = File(directory(context), PREVIOUS_LANGUAGE_FILE)

    // The language to go back to and the file language it was left for, one per line.
    private fun readPreviousLanguage(file: File): Pair<String, String>? {
        if (!file.isFile) return null
        val lines =
            try {
                file.readText(Charsets.UTF_8).split('\n')
            } catch (e: IOException) {
                Log.w(TAG, "Couldn't read the previous app language", e)
                return null
            }
        return lines.getOrNull(0)?.trim()?.let { it to lines.getOrNull(1)?.trim().orEmpty() }
    }

    // Replaces the last export of the same kind, so shares don't pile up in the cache.
    private fun writeExport(
        context: Context,
        name: String,
        bytes: ByteArray,
    ): File {
        val directory = File(context.cacheDir, EXPORT_DIRECTORY).apply { mkdirs() }
        val template = name.endsWith(TEMPLATE_SUFFIX)
        directory
            .listFiles { file -> file.name.startsWith(EXPORT_PREFIX) && file.name.endsWith(TEMPLATE_SUFFIX) == template }
            ?.forEach { it.delete() }
        return File(directory, name.replace(Regex("[^A-Za-z0-9._-]"), "_")).apply { writeBytes(bytes) }
    }

    private fun writeAtomically(
        file: File,
        bytes: ByteArray,
    ) {
        val temporary = File(file.parentFile, "${file.name}.tmp")
        temporary.writeBytes(bytes)
        if (!temporary.renameTo(file)) {
            file.delete()
            if (!temporary.renameTo(file)) throw IOException("Couldn't store ${file.name}")
        }
    }
}
