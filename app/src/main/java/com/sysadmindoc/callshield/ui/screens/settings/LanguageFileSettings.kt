@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.settings

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.FileShareIntent
import com.sysadmindoc.callshield.i18n.ImportReport
import com.sysadmindoc.callshield.i18n.LanguageFileException
import com.sysadmindoc.callshield.i18n.LanguageFileInfo
import com.sysadmindoc.callshield.i18n.LanguageFiles
import com.sysadmindoc.callshield.i18n.LanguageTable
import com.sysadmindoc.callshield.i18n.SkipReason
import com.sysadmindoc.callshield.ui.AppLanguage
import com.sysadmindoc.callshield.ui.scrolledIntoView
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.ui.theme.CatPeach
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.SurfaceBright
import com.sysadmindoc.callshield.ui.theme.hapticTick
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale

private const val TAG = "LanguageFileSettings"
private const val KEYS_SHOWN_PER_REASON = 5

// What the picker offers: JSON and zip (#7), then the types file managers give a file they don't know.
private val LANGUAGE_FILE_TYPES = arrayOf("application/json", "application/zip", "application/x-zip-compressed", "text/plain", "application/octet-stream")

/**
 * Settings, Appearance, Language file (issue #53): import a JSON language
 * file or a zip holding one or a language's strings.xml (#7), export a
 * template or the installed file, remove it with Undo. Import,
 * Undo and Remove move the app language with it (AppLanguage.showLanguageFile),
 * which recreates the activity; the summary and Undo live in LanguageFiles, so
 * they come back on the new screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LanguageFileSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val info by LanguageFiles.info.collectAsStateWithLifecycle()
    val report by LanguageFiles.report.collectAsStateWithLifecycle()
    val undo by LanguageFiles.undo.collectAsStateWithLifecycle()
    val configuration = LocalConfiguration.current
    val shownLocale = remember(configuration) { LanguageFiles.shownLocale(configuration) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { LanguageFiles.activeTable() } }

    val importLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) scope.launchKept { importLanguageFile(context, uri) }
        }
    val startImport = {
        hapticTick(context)
        importLauncher.launch(LANGUAGE_FILE_TYPES)
    }

    SettingsLinkRow(
        title = stringResource(R.string.settings_language_file),
        value = info?.let { statusText(it, shownLocale) } ?: stringResource(R.string.settings_language_file_none),
        icon = Icons.Default.Translate,
        stackValue = true,
        onClick = startImport,
    )
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(start = 40.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LanguageFileButton(stringResource(R.string.settings_language_file_import), Icons.Default.FileOpen, onClick = startImport)
        LanguageFileButton(stringResource(R.string.settings_language_file_export_template), Icons.Default.Share) {
            scope.launchKept { share(context, LanguageFiles::exportTemplate) }
        }
        info?.let { installed ->
            LanguageFileButton(stringResource(R.string.settings_language_file_export), Icons.Default.Share) {
                scope.launchKept { share(context, LanguageFiles::exportActive) }
            }
            LanguageFileButton(stringResource(R.string.settings_feed_mirror_remove), Icons.Default.Delete) {
                hapticTick(context)
                scope.launchKept { removeLanguageFile(context, installed.languageTag) }
            }
        }
    }
    undo?.let { removed ->
        LaunchedEffect(removed) {
            delay((LanguageFiles.UNDO_WINDOW_MS - (SystemClock.elapsedRealtime() - removed.removedAt)).coerceAtLeast(0L))
            LanguageFiles.dismissUndo(removed)
        }
        // Removing the file draws the screen anew, which can leave this below the edge.
        Row(Modifier.fillMaxWidth().scrolledIntoView(removed).padding(start = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.settings_language_file_removed),
                style = MaterialTheme.typography.bodySmall,
                color = CatSubtext,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = {
                    hapticTick(context)
                    scope.launchKept { undoRemoval(context, removed.languageTag) }
                },
            ) {
                Text(stringResource(R.string.profile_undo), color = CatBlue)
            }
        }
    }
    report?.let { LanguageFileReportDialog(it, onClose = LanguageFiles::dismissReport) }
}

@Composable
private fun statusText(
    info: LanguageFileInfo,
    shown: Locale?,
): String {
    val status =
        stringResource(R.string.settings_language_file_status, info.languageName, info.languageTag, info.applied, info.total, info.coverage)
    if (shown != null && LanguageTable.matches(Locale.forLanguageTag(info.languageTag), shown)) return status
    return status + "\n" + stringResource(R.string.settings_language_file_not_showing, info.languageName)
}

@Composable
private fun LanguageFileButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
) {
    OutlinedButton(onClick = onClick) {
        Icon(icon, contentDescription = null, tint = CatBlue)
        Spacer(Modifier.width(6.dp))
        Text(label)
    }
}

@Composable
private fun LanguageFileReportDialog(
    report: ImportReport,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = SurfaceBright,
        icon = { Icon(Icons.Default.Translate, contentDescription = null, tint = if (report.imported) CatBlue else CatPeach) },
        title = {
            Text(
                stringResource(
                    if (report.imported) R.string.settings_language_file_imported_title else R.string.settings_language_file_refused_title,
                ),
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val problem = report.problem
                if (problem != null) {
                    Text(stringResource(problem.messageRes()))
                } else {
                    Text(pluralStringResource(R.plurals.settings_language_file_applied, report.applied, report.applied))
                    report.skipped.forEach { (reason, keys) -> SkippedKeys(reason, keys) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onClose) { Text(stringResource(R.string.cd_close), color = CatBlue) }
        },
    )
}

@Composable
private fun SkippedKeys(
    reason: SkipReason,
    keys: List<String>,
) {
    Column {
        Text(pluralStringResource(reason.pluralRes(), keys.size, keys.size), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(2.dp))
        val more = keys.size - KEYS_SHOWN_PER_REASON
        val shown = keys.take(KEYS_SHOWN_PER_REASON).joinToString("\n")
        Text(
            if (more > 0) shown + "\n" + pluralStringResource(R.plurals.settings_language_file_more_keys, more, more) else shown,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = CatSubtext,
        )
    }
}

private fun LanguageFileException.Problem.messageRes(): Int =
    when (this) {
        LanguageFileException.Problem.READ -> R.string.settings_language_file_error_read
        LanguageFileException.Problem.FORMAT -> R.string.settings_language_file_error_format
        LanguageFileException.Problem.LANGUAGE -> R.string.settings_language_file_error_language
        LanguageFileException.Problem.ARCHIVE -> R.string.settings_language_file_error_archive
        LanguageFileException.Problem.ARCHIVE_PATH -> R.string.settings_language_file_error_archive_path
        LanguageFileException.Problem.ARCHIVE_EMPTY -> R.string.settings_language_file_error_archive_empty
        LanguageFileException.Problem.ARCHIVE_LANGUAGES -> R.string.settings_language_file_error_archive_languages
        LanguageFileException.Problem.ARCHIVE_SIZE -> R.string.settings_language_file_error_archive_size
        LanguageFileException.Problem.ARCHIVE_XML -> R.string.settings_language_file_error_archive_xml
    }

private fun SkipReason.pluralRes(): Int =
    when (this) {
        SkipReason.UNKNOWN_KEY -> R.plurals.settings_language_file_skipped_unknown_key
        SkipReason.ENGLISH_ONLY -> R.plurals.settings_language_file_skipped_english_only
        SkipReason.WRONG_KIND -> R.plurals.settings_language_file_skipped_wrong_kind
        SkipReason.BAD_TEXT -> R.plurals.settings_language_file_skipped_bad_text
        SkipReason.PLACEHOLDERS -> R.plurals.settings_language_file_skipped_placeholders
        SkipReason.PLURAL_FORMS -> R.plurals.settings_language_file_skipped_plural_forms
        SkipReason.MALFORMED -> R.plurals.settings_language_file_skipped_malformed
    }

// Runs to the end even when the tap recreates the activity or leaves the screen.
private fun CoroutineScope.launchKept(block: suspend () -> Unit) {
    launch(start = CoroutineStart.ATOMIC) { withContext(NonCancellable) { block() } }
}

private suspend fun importLanguageFile(
    context: Context,
    uri: Uri,
) {
    val report = LanguageFiles.import(context, uri)
    val tag = report.languageTag
    if (report.imported && tag != null) context.languageFileActivity()?.let { AppLanguage.showLanguageFile(it, tag) }
}

private suspend fun removeLanguageFile(
    context: Context,
    languageTag: String,
) {
    val removed = withContext(Dispatchers.IO) { LanguageFiles.remove(context) }
    if (removed) context.languageFileActivity()?.let { AppLanguage.leaveLanguageFile(it, languageTag) }
}

private suspend fun undoRemoval(
    context: Context,
    languageTag: String,
) {
    val restored = withContext(Dispatchers.IO) { LanguageFiles.undoRemove(context) }
    if (restored) context.languageFileActivity()?.let { AppLanguage.showLanguageFile(it, languageTag) }
}

// Writes the export and opens the share sheet; a toast says so when either fails.
private suspend fun share(
    context: Context,
    export: (Context) -> File?,
) {
    val chooser =
        withContext(Dispatchers.IO) {
            try {
                export(context)?.let { file ->
                    FileShareIntent.chooser(
                        FileShareIntent.forFile(context, file, mimeType = "application/json", subject = file.name),
                        context.getString(R.string.settings_language_file),
                    )
                }
            } catch (e: IOException) {
                Log.w(TAG, "Couldn't write the language file export", e)
                null
            } catch (e: IllegalArgumentException) {
                // FileProvider refusing the path.
                Log.w(TAG, "Couldn't share the language file export", e)
                null
            }
        }
    val started =
        chooser != null &&
            try {
                context.startActivity(chooser)
                true
            } catch (e: ActivityNotFoundException) {
                Log.w(TAG, "No app to share the language file with", e)
                false
            }
    if (!started) Toast.makeText(context, context.getString(R.string.export_share_failed), Toast.LENGTH_LONG).show()
}

private tailrec fun Context.languageFileActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.languageFileActivity()
        else -> null
    }
