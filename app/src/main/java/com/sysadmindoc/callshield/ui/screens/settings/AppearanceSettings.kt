@file:Suppress("TooManyFunctions", "ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.callshield.BuildConfig
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.i18n.LanguageFiles
import com.sysadmindoc.callshield.ui.AppLanguage
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Theme, language and language file. */
@Composable
internal fun AppearanceSettings(viewModel: MainViewModel) {
    val appTheme by viewModel.appTheme.collectAsStateWithLifecycle()
    var showThemeDialog by rememberSaveable { mutableStateOf(false) }
    var showLanguageDialog by rememberSaveable { mutableStateOf(false) }
    val languageFile by LanguageFiles.info.collectAsStateWithLifecycle()
    val languageOptions = AppLanguage.options()
    val currentLanguageTag = AppLanguage.currentLanguageTag(extraTag = languageFile?.languageTag)
    // An installed file's language joins the list when the app doesn't ship it (AppLanguage.showLanguageFile).
    val fileOption = languageFile?.takeIf { file -> languageOptions.none { it.languageTag.equals(file.languageTag, ignoreCase = true) } }
    val currentLanguageLabel =
        if (fileOption != null && currentLanguageTag == fileOption.languageTag) {
            stringResource(R.string.settings_language_file_option, fileOption.languageName)
        } else {
            stringResource((languageOptions.firstOrNull { it.languageTag == currentLanguageTag } ?: languageOptions.first()).labelRes)
        }
    SettingsCard(stringResource(R.string.settings_appearance)) {
        SettingsLinkRow(
            title = stringResource(R.string.settings_theme),
            value = stringResource(appTheme.labelResource()),
            icon = Icons.Default.Palette,
            modifier = Modifier.testTag(SETTINGS_THEME_ROW_TAG),
            onClick = { showThemeDialog = true },
        )
        GradientDivider()
        SettingsLinkRow(
            title = stringResource(R.string.settings_language),
            value = currentLanguageLabel,
            icon = Icons.Default.Language,
            onClick = { showLanguageDialog = true },
        )
        GradientDivider()
        LanguageFileSettings()
        GradientDivider()
        MessengerCallsRow(viewModel)
    }

    if (showThemeDialog) {
        ThemePickerDialog(
            current = appTheme,
            onPick = {
                viewModel.setAppTheme(it)
                showThemeDialog = false
            },
            onDismiss = { showThemeDialog = false },
        )
    }

    if (showLanguageDialog) {
        AlertDialog(
            onDismissRequest = { showLanguageDialog = false },
            containerColor = SurfaceBright,
            icon = { Icon(Icons.Default.Language, contentDescription = null, tint = CatBlue) },
            title = { Text(stringResource(R.string.settings_language_dialog_title)) },
            text = {
                Column {
                    languageOptions.forEach { option ->
                        LanguageOptionRow(
                            label = stringResource(option.labelRes),
                            selected = option.languageTag == currentLanguageTag,
                            onClick = {
                                showLanguageDialog = false
                                AppLanguage.selectLanguage(option.languageTag)
                            },
                        )
                    }
                    fileOption?.let { file ->
                        LanguageOptionRow(
                            label = stringResource(R.string.settings_language_file_option, file.languageName),
                            selected = currentLanguageTag == file.languageTag,
                            onClick = {
                                showLanguageDialog = false
                                AppLanguage.selectLanguage(file.languageTag, extraTag = file.languageTag)
                            },
                        )
                    }
                    if (BuildConfig.DEBUG) {
                        Text(
                            stringResource(R.string.settings_language_debug_only),
                            style = MaterialTheme.typography.labelSmall,
                            color = CatSubtext,
                        )
                    }
                }
            },
            confirmButton = {},
        )
    }
}

@Composable
private fun LanguageOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                // selectable (not clickable) so TalkBack
                // announces the radio role and which
                // language is currently active — matching
                // the theme dialog above.
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = onClick,
                ).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            colors = RadioButtonDefaults.colors(selectedColor = CatBlue),
        )
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}

/** Theme radio list, shared by Settings and the More tab's Appearance row. */
@Composable
internal fun ThemePickerDialog(
    current: AppThemeMode,
    onPick: (AppThemeMode) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceBright,
        icon = { Icon(Icons.Default.Palette, contentDescription = null, tint = CatGreen) },
        title = { Text(stringResource(R.string.settings_theme_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                AppThemeMode.entries.forEach { option ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = option == current,
                                    role = Role.RadioButton,
                                    onClick = { onPick(option) },
                                ).testTag("settings_theme_option_${option.storageValue}")
                                .padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = option == current,
                            onClick = null,
                            colors = RadioButtonDefaults.colors(selectedColor = CatGreen),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(option.labelResource()),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            }
        },
        confirmButton = {},
    )
}

internal fun AppThemeMode.labelResource(): Int =
    when (this) {
        AppThemeMode.System -> R.string.settings_theme_system
        AppThemeMode.Light -> R.string.settings_theme_light
        AppThemeMode.Graphite -> R.string.settings_theme_graphite
        AppThemeMode.Amoled -> R.string.settings_theme_amoled
    }

/** Messenger call buttons (#57): the installed apps that show one, and the sheet with a switch each. */
@Composable
internal fun MessengerCallsRow(viewModel: MainViewModel) {
    val context = LocalContext.current
    val switchedOff by viewModel.messengerCallsOff.collectAsStateWithLifecycle()
    var showSheet by rememberSaveable { mutableStateOf(false) }
    // Looked up again when the sheet closes, so an app installed meanwhile counts.
    val installed by produceState<List<MessengerSwitchUi>?>(initialValue = null, showSheet) {
        value = withContext(Dispatchers.IO) { messengerSwitches(context.packageManager).filter { it.installed } }
    }
    val value =
        installed?.let { apps ->
            val shown = apps.filter { it.app.packageName !in switchedOff }
            when {
                apps.isEmpty() -> stringResource(R.string.settings_messenger_calls_none_installed)
                shown.isEmpty() -> stringResource(R.string.settings_messenger_calls_all_off)
                else -> shown.joinToString(", ") { it.label }
            }
        } ?: ""
    SettingsLinkRow(
        title = stringResource(R.string.settings_messenger_calls),
        value = value,
        icon = Icons.Default.Call,
        stackValue = true,
        modifier = Modifier.testTag(SETTINGS_MESSENGER_CALLS_TAG),
        onClick = { showSheet = true },
    )
    if (showSheet) {
        MessengerCallsSheet(
            switchedOff = switchedOff,
            onToggle = { packageName, enabled -> viewModel.setMessengerCallEnabled(packageName, enabled) },
            onDismiss = { showSheet = false },
        )
    }
}

internal const val SETTINGS_MESSENGER_CALLS_TAG = "settings_messenger_calls"
