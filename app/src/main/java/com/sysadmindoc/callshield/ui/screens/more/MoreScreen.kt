package com.sysadmindoc.callshield.ui.screens.more

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.callshield.BuildConfig
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.AppUpdateStatus
import com.sysadmindoc.callshield.data.FileShareIntent
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.service.CrashReporter
import com.sysadmindoc.callshield.ui.DatabaseDateLines
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.SettingsPinGate
import com.sysadmindoc.callshield.ui.rememberPredictiveBack
import com.sysadmindoc.callshield.ui.screens.main.DashboardHeroMode
import com.sysadmindoc.callshield.ui.screens.main.buildDashboardStatusModel
import com.sysadmindoc.callshield.ui.screens.main.rememberNowTick
import com.sysadmindoc.callshield.ui.screens.settings.SettingsScreen
import com.sysadmindoc.callshield.ui.screens.settings.ThemePickerDialog
import com.sysadmindoc.callshield.ui.screens.stats.StatsScreen
import com.sysadmindoc.callshield.ui.theme.*
import com.sysadmindoc.callshield.util.relativeTimeSpan
import java.text.NumberFormat

@Composable
fun MoreScreen(
    viewModel: MainViewModel,
    currentView: Int,
    onViewChange: (Int) -> Unit,
    onOpenLookup: () -> Unit = {},
) {
    val backGesture = rememberPredictiveBack(enabled = currentView != 0) { onViewChange(0) }

    Box(Modifier.fillMaxSize().then(backGesture).background(Black)) {
        when (currentView) {
            1 -> {
                StatsScreen(viewModel)
            }

            2 -> {
                // Every way into Settings comes through here, so this is where the caregiver PIN asks.
                SettingsPinGate(viewModel) { SettingsScreen(viewModel) }
            }

            3 -> {
                ChangelogScreen()
            }

            PROTECTION_TEST_VIEW -> {
                ProtectionTestScreen()
            }

            MY_REPORTS_VIEW -> {
                MyReportsScreen(viewModel)
            }

            else -> {
                MoreHub(
                    viewModel = viewModel,
                    onStats = { onViewChange(1) },
                    onSettings = { onViewChange(2) },
                    onChangelog = { onViewChange(3) },
                    onTest = { onViewChange(PROTECTION_TEST_VIEW) },
                    onReports = { onViewChange(MY_REPORTS_VIEW) },
                    onReportNumber = onOpenLookup,
                )
            }
        }
    }
}

/** Home's own answer, so the two can't disagree: protection is on, but the screening role or a permission it needs is missing. */
private fun protectionNeedsSetup(
    context: Context,
    callsOn: Boolean,
    textsOn: Boolean,
): Boolean =
    buildDashboardStatusModel(
        blockCallsEnabled = callsOn,
        blockSmsEnabled = textsOn,
        callPermissionsReady = CallShieldPermissions.hasCallProtectionPermissions(context),
        smsPermissionsReady = CallShieldPermissions.hasSmsProtectionPermissions(context),
        permissionsReady = CallShieldPermissions.missingEnabledProtectionPermissions(context, callsOn, textsOn).isEmpty(),
        spamDatabaseReady = true,
        callScreenerReady = CallShieldPermissions.hasCallScreeningRole(context.getSystemService(RoleManager::class.java)),
        overlayGranted = true,
        notificationsGranted = true,
    ).heroMode == DashboardHeroMode.SetupNeeded

@Suppress("CyclomaticComplexMethod", "LongMethod")
@Composable
fun MoreHub(
    viewModel: MainViewModel,
    onStats: () -> Unit,
    onSettings: () -> Unit,
    onChangelog: () -> Unit,
    onTest: () -> Unit,
    onReports: () -> Unit = {},
    onReportNumber: () -> Unit = {},
) {
    val context = LocalContext.current
    val spamCount by viewModel.spamCount.collectAsStateWithLifecycle()
    val blockedToday by viewModel.blockedToday.collectAsStateWithLifecycle()
    val blockCallsEnabled by viewModel.blockCallsEnabled.collectAsStateWithLifecycle()
    val blockSmsEnabled by viewModel.blockSmsEnabled.collectAsStateWithLifecycle()
    val lastSync by viewModel.lastSyncTimestamp.collectAsStateWithLifecycle()
    val databaseUpdated by viewModel.databaseUpdated.collectAsStateWithLifecycle()
    val appUpdateChecksEnabled by viewModel.appUpdateChecksEnabled.collectAsStateWithLifecycle()
    val strictOffline by viewModel.strictOfflineEnabled.collectAsStateWithLifecycle()
    val appUpdateState by viewModel.appUpdateState.collectAsStateWithLifecycle()
    val appTheme by viewModel.appTheme.collectAsStateWithLifecycle()
    var showThemeDialog by rememberSaveable { mutableStateOf(false) }
    val appVersion = "v${BuildConfig.VERSION_NAME}"
    val localizedSpamCount =
        remember(spamCount) {
            spamCount?.let(NumberFormat.getIntegerInstance()::format) ?: "—"
        }
    val localizedBlockedToday =
        remember(blockedToday) {
            NumberFormat.getIntegerInstance().format(blockedToday)
        }
    // Back from Android's settings, a permission or the screening role may have changed.
    var permissionTick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { permissionTick++ }
    val setupNeeded =
        remember(context, blockCallsEnabled, blockSmsEnabled, permissionTick) { protectionNeedsSetup(context, blockCallsEnabled, blockSmsEnabled) }
    val protectionLabel =
        when {
            setupNeeded -> stringResource(R.string.dashboard_setup_needed)
            blockCallsEnabled && blockSmsEnabled -> stringResource(R.string.more_snapshot_calls_texts)
            blockCallsEnabled -> stringResource(R.string.more_snapshot_calls)
            blockSmsEnabled -> stringResource(R.string.more_snapshot_texts)
            else -> stringResource(R.string.more_snapshot_paused)
        }
    // Re-emits every minute so "Last checked: 5 minutes ago" advances while the screen is open,
    // matching the Dashboard's rolling clock instead of freezing at composition.
    val now = rememberNowTick()
    val syncLabel =
        when {
            lastSync <= 0L -> {
                stringResource(R.string.more_snapshot_never_synced)
            }

            else -> {
                relativeTimeSpan(lastSync, now)?.let { stringResource(R.string.dashboard_synced_ago, it) }
                    ?: stringResource(R.string.dashboard_synced_just_now)
            }
        }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // The top bar already says "More", so the page heading names what's here.
            Text(
                stringResource(R.string.more_heading),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = CatText,
            )
            Text(stringResource(R.string.more_intro), style = MaterialTheme.typography.bodyMedium, color = CatSubtext)
        }
        PremiumCard {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionHeader(stringResource(R.string.more_protection_status))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(
                        imageVector = if (setupNeeded) Icons.Default.Security else Icons.Default.VerifiedUser,
                        contentDescription = null,
                        tint = if (setupNeeded) CatYellow else CatGreen,
                        modifier = Modifier.size(56.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            protectionLabel,
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (setupNeeded) CatYellow else CatText,
                        )
                        Text(syncLabel, style = MaterialTheme.typography.bodyMedium, color = CatSubtext)
                        DatabaseDateLines(databaseUpdated, now)
                    }
                }
                Spacer(Modifier.height(2.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MoreMetric(
                        localizedSpamCount,
                        stringResource(R.string.more_snapshot_database),
                        Modifier.weight(1f),
                    )
                    MoreMetricDivider()
                    MoreMetric(
                        localizedBlockedToday,
                        stringResource(R.string.more_snapshot_today),
                        Modifier.weight(1f),
                    )
                    MoreMetricDivider()
                    MoreMetric(appVersion, stringResource(R.string.more_snapshot_version), Modifier.weight(1f))
                }
            }
        }

        // Opens the theme picker in place. Sending it to Settings left the user on
        // the Protection card with the theme row out of sight.
        AppearanceRow(theme = appTheme, onClick = { showThemeDialog = true })

        MoreSection(stringResource(R.string.more_section_tools)) {
            MoreNavCard(
                Icons.Default.Verified,
                stringResource(R.string.more_protection_test),
                stringResource(R.string.more_protection_test_subtitle),
                CatGreen,
                onTest,
                outlined = true,
            )
            Spacer(Modifier.height(8.dp))
            MoreNavCard(
                Icons.Default.Settings,
                stringResource(R.string.more_settings),
                stringResource(R.string.more_settings_subtitle),
                CatGreen,
                onSettings,
                modifier = Modifier.fillMaxWidth(),
                outlined = true,
            )
            Spacer(Modifier.height(8.dp))
            MoreNavCard(
                Icons.Default.BarChart,
                stringResource(R.string.more_statistics),
                stringResource(R.string.more_statistics_subtitle),
                CatGreen,
                onStats,
                outlined = true,
            )
            Spacer(Modifier.height(8.dp))
            MoreNavCard(
                Icons.Default.Flag,
                stringResource(R.string.more_my_reports),
                stringResource(R.string.more_my_reports_subtitle),
                CatGreen,
                onReports,
                outlined = true,
            )
        }

        MoreSection(stringResource(R.string.more_section_release)) {
            MoreNavCard(
                Icons.Default.NewReleases,
                stringResource(R.string.more_whats_new),
                stringResource(R.string.more_whats_new_subtitle),
                CatSubtext,
                onChangelog,
                outlined = true,
            )
            Spacer(Modifier.height(8.dp))
            AppUpdatePreferenceRow(
                enabled = appUpdateChecksEnabled,
                strictOffline = strictOffline,
                status = appUpdateState.status,
                latestTag = appUpdateState.latestTag,
                onEnabledChange = viewModel::setAppUpdateChecks,
                onCheckNow = viewModel::checkForAppUpdate,
            )
            if (appUpdateState.status == AppUpdateStatus.UPDATE_AVAILABLE) {
                appUpdateState.releaseUrl?.let { releaseUrl ->
                    QuickLink(
                        icon = Icons.Default.SystemUpdate,
                        label = stringResource(R.string.more_update_available, appUpdateState.latestTag ?: ""),
                        subtitle = stringResource(R.string.more_update_available_subtitle),
                        color = CatGreen,
                    ) { launchExternalLink(context, releaseUrl) }
                }
                appUpdateState.checksumUrl?.let { checksumUrl ->
                    QuickLink(
                        icon = Icons.Default.VerifiedUser,
                        label = stringResource(R.string.more_update_checksum),
                        subtitle = stringResource(R.string.more_update_checksum_subtitle),
                        color = CatSubtext,
                    ) { launchExternalLink(context, checksumUrl) }
                }
            }
            Spacer(Modifier.height(8.dp))
            MoreNavCard(
                Icons.Default.Description,
                stringResource(R.string.more_share_crash_log),
                stringResource(R.string.more_share_crash_log_subtitle),
                CatSubtext,
                onClick = {
                    val intent = CrashReporter.shareLatestCrashIntent(context)
                    if (intent != null) {
                        context.startActivity(FileShareIntent.chooser(intent, null))
                    } else {
                        Toast.makeText(context, R.string.more_no_crash_logs, Toast.LENGTH_SHORT).show()
                    }
                },
                outlined = true,
            )
        }

        MoreSection(stringResource(R.string.more_section_support)) {
            QuickLink(
                Icons.Default.Code,
                stringResource(R.string.more_github_repo),
                stringResource(R.string.more_github_repo_subtitle),
                CatSubtext,
            ) {
                launchExternalLink(context, "https://github.com/SysAdminDoc/CallShield")
            }
            QuickLink(
                Icons.Default.BugReport,
                stringResource(R.string.more_report_bug),
                stringResource(R.string.more_report_bug_subtitle),
                CatSubtext,
            ) {
                launchExternalLink(context, "https://github.com/SysAdminDoc/CallShield/issues/new")
            }
            QuickLink(
                Icons.Default.Star,
                stringResource(R.string.more_star_github),
                stringResource(R.string.more_star_github_subtitle),
                CatSubtext,
            ) {
                launchExternalLink(context, "https://github.com/SysAdminDoc/CallShield")
            }
            // Lookup, where Report sends the anonymous report that counts. The
            // GitHub form files a public issue that isn't read into the database automatically.
            QuickLink(
                Icons.Default.Flag,
                stringResource(R.string.more_report_spam_number),
                stringResource(R.string.more_report_spam_number_subtitle),
                CatSubtext,
                external = false,
                onClick = onReportNumber,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_callshield_brand_art),
                contentDescription = null,
                modifier = Modifier.size(30.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleMedium,
                    color = CatText,
                )
                Text(
                    "$appVersion · ${stringResource(R.string.more_license)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = CatSubtext,
                )
            }
        }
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
}

@Composable
private fun AppearanceRow(
    theme: AppThemeMode,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
    ) {
        PremiumIconTile(icon = Icons.Default.Palette, color = CatSubtext, size = 34.dp, iconSize = 19.dp)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
            Text(
                stringResource(R.string.more_appearance),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = CatText,
            )
            Text(
                stringResource(theme.labelResource()),
                style = MaterialTheme.typography.bodySmall,
                color = CatSubtext,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            ThemeSwatch(Color(0xFF83908B), theme == AppThemeMode.System)
            ThemeSwatch(Color(0xFFE5EAE5), theme == AppThemeMode.Light)
            ThemeSwatch(Color(0xFF29333E), theme == AppThemeMode.Graphite)
            ThemeSwatch(Color.Black, theme == AppThemeMode.Amoled)
        }
        Spacer(Modifier.width(8.dp))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = CatOverlay)
    }
}

@Composable
private fun ThemeSwatch(
    color: Color,
    selected: Boolean,
) {
    Box(
        modifier =
            Modifier
                .size(if (selected) 20.dp else 14.dp)
                .background(if (selected) CatGreen.copy(alpha = 0.16f) else Color.Transparent, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(12.dp).background(color, CircleShape))
    }
}

private fun AppThemeMode.labelResource(): Int =
    when (this) {
        AppThemeMode.System -> R.string.settings_theme_system
        AppThemeMode.Light -> R.string.settings_theme_light
        AppThemeMode.Graphite -> R.string.settings_theme_graphite
        AppThemeMode.Amoled -> R.string.settings_theme_amoled
    }

@Composable
private fun AppUpdatePreferenceRow(
    enabled: Boolean,
    strictOffline: Boolean,
    status: AppUpdateStatus,
    latestTag: String?,
    onEnabledChange: (Boolean) -> Unit,
    onCheckNow: () -> Unit,
) {
    val statusText =
        when (status) {
            AppUpdateStatus.UPDATE_AVAILABLE -> stringResource(R.string.more_update_available_subtitle)
            AppUpdateStatus.UP_TO_DATE -> stringResource(R.string.more_update_current, latestTag ?: "")
            AppUpdateStatus.INSTALLED_NEWER -> stringResource(R.string.more_update_installed_newer, latestTag ?: "")
            AppUpdateStatus.MALFORMED_RELEASE -> stringResource(R.string.more_update_malformed)
            AppUpdateStatus.UNAVAILABLE -> stringResource(R.string.more_update_unavailable)
            AppUpdateStatus.NEVER_CHECKED -> stringResource(R.string.more_update_never_checked)
        }
    LedgerCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            // The row toggles, so TalkBack names the switch and the text can be tapped.
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(value = enabled, role = Role.Switch, onValueChange = onEnabledChange),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PremiumIconTile(icon = Icons.Default.SystemUpdate, color = CatSubtext, size = 34.dp, iconSize = 18.dp)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.more_update_checks),
                        color = CatText,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    // The off text is the privacy promise, so it gets room to finish.
                    Text(
                        when {
                            !enabled -> stringResource(R.string.more_update_checks_off)
                            strictOffline -> stringResource(R.string.more_update_offline)
                            else -> statusText
                        },
                        color = CatSubtext,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Switch(checked = enabled, onCheckedChange = null)
            }
            if (enabled && !strictOffline) {
                TextButton(
                    onClick = onCheckNow,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    Text(stringResource(R.string.more_update_check_now), color = CatGreen)
                }
            }
        }
    }
}

@Composable
private fun MoreSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SectionHeader(title)
        Spacer(Modifier.height(2.dp))
        content()
        Spacer(Modifier.height(4.dp))
        GradientDivider()
    }
}

@Composable
private fun RowScope.MoreMetric(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    // One TalkBack stop per metric, so each value is read with its label.
    Column(modifier = modifier.semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = CatText)
        Text(label, style = MaterialTheme.typography.bodySmall, color = CatSubtext)
    }
}

@Composable
private fun MoreMetricDivider() {
    Box(Modifier.width(1.dp).height(44.dp).background(DividerColor))
}

@Composable
fun MoreNavCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    color: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    outlined: Boolean = false,
) {
    val rowContent: @Composable RowScope.() -> Unit = {
        PremiumIconTile(icon = icon, color = color, size = 34.dp, iconSize = 19.dp)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = CatText)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = CatSubtext,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            // Decorative: the row's title and subtitle already name the target,
            // and TalkBack merges descendants — a description here just appends
            // "View details" to every row.
            contentDescription = null,
            tint = CatOverlay,
        )
    }
    if (outlined) {
        LedgerCard(onClick = onClick, modifier = modifier) {
            // The minimum height sits on the row so a short subtitle stays centered
            // instead of leaving an empty band under it.
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = rowContent,
            )
        }
    } else {
        TextButton(
            onClick = onClick,
            modifier = modifier.heightIn(min = 50.dp),
            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
            content = rowContent,
        )
    }
}

@Suppress("LongParameterList")
@Composable
fun QuickLink(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    subtitle: String,
    color: androidx.compose.ui.graphics.Color,
    external: Boolean = true,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
    ) {
        PremiumIconTile(icon = icon, color = color, size = 34.dp, iconSize = 18.dp)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
            Text(label, color = CatText, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                subtitle,
                color = CatSubtext,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            if (external) Icons.AutoMirrored.Filled.OpenInNew else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            // Only the external-link variant carries information; the plain
            // forward chevron is decorative next to the visible label.
            contentDescription = if (external) stringResource(R.string.cd_open_external) else null,
            tint = CatOverlay,
            modifier = Modifier.size(16.dp),
        )
    }
}

private fun launchExternalLink(
    context: Context,
    url: String,
) {
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
    } catch (_: android.content.ActivityNotFoundException) {
        // Browserless devices (managed profiles, minimal AOSP builds) must not
        // crash on a Quick Link tap — the FTC report path already handles this.
        android.widget.Toast
            .makeText(context, context.getString(R.string.link_no_browser), android.widget.Toast.LENGTH_SHORT)
            .show()
    }
}

/** More's view number for My reports; MainActivity titles it. */
internal const val MY_REPORTS_VIEW = 5

/** The sub-view id for the Protection test. Home opens it for calls that rang unchecked. */
internal const val PROTECTION_TEST_VIEW = 4
