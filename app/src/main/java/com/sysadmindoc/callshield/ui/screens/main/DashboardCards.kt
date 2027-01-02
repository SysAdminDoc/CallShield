package com.sysadmindoc.callshield.ui.screens.main

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.PhoneCallback
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PhoneDisabled
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SpeakerNotesOff
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.BlockingProfiles
import com.sysadmindoc.callshield.data.ExpectingCall
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.model.AppReleaseNotice
import com.sysadmindoc.callshield.permissions.BackgroundExecutionRisk
import com.sysadmindoc.callshield.ui.DatabaseDateLines
import com.sysadmindoc.callshield.ui.SyncState
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatMauve
import com.sysadmindoc.callshield.ui.theme.CatMuted
import com.sysadmindoc.callshield.ui.theme.CatOverlay
import com.sysadmindoc.callshield.ui.theme.CatPeach
import com.sysadmindoc.callshield.ui.theme.CatRed
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatTeal
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.ui.theme.CatYellow
import com.sysadmindoc.callshield.ui.theme.GradientDivider
import com.sysadmindoc.callshield.ui.theme.HeroGradient
import com.sysadmindoc.callshield.ui.theme.PremiumActionButton
import com.sysadmindoc.callshield.ui.theme.PremiumCard
import com.sysadmindoc.callshield.ui.theme.PremiumCompactButton
import com.sysadmindoc.callshield.ui.theme.PremiumIconTile
import com.sysadmindoc.callshield.ui.theme.SectionHeader
import com.sysadmindoc.callshield.ui.theme.ShapeSm
import com.sysadmindoc.callshield.ui.theme.hapticConfirm
import com.sysadmindoc.callshield.ui.theme.hapticTick
import com.sysadmindoc.callshield.util.relativeTimeSpan
import com.sysadmindoc.callshield.util.startActivitySafely
import kotlinx.coroutines.delay
import java.text.NumberFormat
import java.util.Date

/** A newer release announced by the signed feed: open its page, or hide it until the next one. */
@Composable
internal fun AppReleaseNoticeCard(
    notice: AppReleaseNotice,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    PremiumCard(modifier = Modifier.fillMaxWidth(), accentColor = CatGreen) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PremiumIconTile(
                icon = Icons.Default.SystemUpdate,
                color = CatGreen,
                size = 38.dp,
                iconSize = 20.dp,
                showContainer = true,
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = stringResource(R.string.release_notice_title, notice.versionName),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = CatText,
                )
                Text(
                    text = stringResource(R.string.release_notice_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = CatSubtext,
                    maxLines = 2,
                )
            }
            PremiumCompactButton(
                label = stringResource(R.string.release_notice_open),
                icon = Icons.Default.SystemUpdate,
                color = CatGreen,
                onClick = onOpen,
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = stringResource(R.string.release_notice_dismiss),
                    tint = CatSubtext,
                )
            }
        }
    }
}

/** Calls rang this week that CallShield never checked; the Protection test shows what went wrong. */
@Composable
internal fun UncheckedCallsCard(
    count: Int,
    onOpenProtectionTest: () -> Unit,
) {
    PremiumCard(modifier = Modifier.fillMaxWidth(), accentColor = CatYellow, onClick = onOpenProtectionTest) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PremiumIconTile(
                icon = Icons.Default.Warning,
                color = CatYellow,
                size = 38.dp,
                iconSize = 20.dp,
                showContainer = true,
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = stringResource(R.string.dashboard_unchecked_calls_title, NumberFormat.getIntegerInstance().format(count)),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = CatText,
                )
                Text(
                    text = stringResource(R.string.dashboard_unchecked_calls_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = CatSubtext,
                )
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = CatOverlay, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
internal fun BackgroundExecutionWarning(
    risk: BackgroundExecutionRisk,
    showMiuiAction: Boolean,
    onOpenBatterySettings: () -> Unit,
    onOpenMiuiSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val title: String
    val body: String
    when (risk) {
        BackgroundExecutionRisk.BackgroundRestricted -> {
            title = stringResource(R.string.dashboard_background_restricted_title)
            body = stringResource(R.string.dashboard_background_restricted_body)
        }

        BackgroundExecutionRisk.NotBatteryExempt -> {
            title = stringResource(R.string.dashboard_background_battery_title)
            body = stringResource(R.string.dashboard_background_battery_body)
        }

        BackgroundExecutionRisk.Ok -> {
            return
        }
    }

    PremiumCard(modifier = Modifier.fillMaxWidth(), accentColor = CatYellow) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PremiumIconTile(
                    icon = Icons.Default.Warning,
                    color = CatYellow,
                    size = 38.dp,
                    iconSize = 20.dp,
                    showContainer = true,
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = CatText,
                    )
                    Text(
                        text = body,
                        style = MaterialTheme.typography.bodySmall,
                        color = CatSubtext,
                        maxLines = 2,
                    )
                }
                IconButton(onClick = onOpenBatterySettings, modifier = Modifier.size(40.dp)) {
                    Icon(
                        Icons.Default.Settings,
                        contentDescription = stringResource(R.string.dashboard_background_battery_action),
                        tint = CatYellow,
                    )
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Default.Check,
                        contentDescription = stringResource(R.string.dashboard_background_dismiss),
                        tint = CatGreen,
                    )
                }
            }
            if (showMiuiAction) {
                PremiumCompactButton(
                    label = stringResource(R.string.dashboard_background_miui_action),
                    icon = Icons.Default.Settings,
                    color = CatMauve,
                    onClick = onOpenMiuiSettings,
                    modifier = Modifier.align(Alignment.End),
                )
            }
        }
    }
}

@Suppress("LongMethod", "LongParameterList")
@Composable
internal fun DashboardHeroCard(
    modifier: Modifier = Modifier,
    dashboardStatus: DashboardStatusModel,
    heroTitle: String,
    heroSubtitle: String,
    requiredSetupComplete: Int,
    requiredSetupTotal: Int,
    blockedCallsThisWeek: Int = 0,
    blockedSmsThisWeek: Int = 0,
    engineCount: Int,
    lastSync: Long,
    lastSyncSource: String,
    databaseUpdated: String = "",
    syncState: SyncState,
    heroAction: HeroAction?,
    strictOffline: Boolean = false,
    databaseCount: Int? = 0,
    onSyncDatabase: () -> Unit = {},
) {
    val numberFormatter = remember { NumberFormat.getIntegerInstance() }
    val now = rememberNowTick()
    val heroColor =
        when (dashboardStatus.heroMode) {
            DashboardHeroMode.Active -> CatGreen
            DashboardHeroMode.SetupNeeded -> CatYellow
            DashboardHeroMode.Disabled -> CatRed
        }
    val syncAge =
        when {
            lastSync <= 0L && lastSyncSource == SpamRepository.SYNC_SOURCE_BUNDLED -> {
                stringResource(R.string.dashboard_database_bundled_ready)
            }

            lastSync <= 0L -> {
                stringResource(R.string.dashboard_not_synced)
            }

            else -> {
                relativeTimeSpan(lastSync, now)?.let { stringResource(R.string.dashboard_synced_ago, it) }
                    ?: stringResource(R.string.dashboard_synced_just_now)
            }
        }
    // Strict offline mode is why nothing is refreshing, so the age reads as informational, not as stale.
    val syncLabel = if (strictOffline) stringResource(R.string.dashboard_sync_offline, syncAge) else syncAge
    // Offline, a sync can only load the copy that came with the app, so the
    // button stays only while the database is empty (#62).
    val showSyncButton = !strictOffline || databaseCount == 0
    Column(
        modifier = modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionHeader(stringResource(R.string.dashboard_live_protection), heroColor)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = heroTitle,
                    style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold,
                    color = CatText,
                )
                Text(
                    text = heroSubtitle,
                    style = MaterialTheme.typography.bodyLarge,
                    color = CatSubtext,
                )
            }
            // With large text the title needs this width: it broke in the middle of words beside the icon.
            if (LocalDensity.current.fontScale < LARGE_TEXT_SCALE) {
                Box(
                    modifier = Modifier.size(82.dp).background(HeroGradient),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (dashboardStatus.heroMode == DashboardHeroMode.Active) Icons.Default.VerifiedUser else Icons.Default.Security,
                        contentDescription = null,
                        tint = heroColor,
                        modifier = Modifier.size(62.dp),
                    )
                }
            }
        }
        heroAction?.takeIf { it.icon != Icons.Default.Sync }?.let { action ->
            PremiumActionButton(
                label = action.label,
                icon = action.icon,
                color = CatGreen,
                onClick = action.onClick,
                enabled = syncState !is SyncState.Syncing || action.icon != Icons.Default.Sync,
                loading = syncState is SyncState.Syncing && action.icon == Icons.Default.Sync,
                modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
            )
        }
        if (LocalDensity.current.fontScale >= LARGE_TEXT_SCALE) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Sync, contentDescription = null, tint = heroColor, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(syncLabel, style = MaterialTheme.typography.bodyMedium, color = CatSubtext)
                        DatabaseDateLines(databaseUpdated, now)
                    }
                }
                if (showSyncButton) {
                    PremiumActionButton(
                        label = stringResource(R.string.dashboard_sync_database),
                        icon = Icons.Default.Sync,
                        color = CatGreen,
                        onClick = heroAction?.takeIf { it.icon == Icons.Default.Sync }?.onClick ?: onSyncDatabase,
                        enabled = syncState !is SyncState.Syncing,
                        loading = syncState is SyncState.Syncing,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Default.Sync, contentDescription = null, tint = heroColor, modifier = Modifier.size(20.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(syncLabel, style = MaterialTheme.typography.bodyMedium, color = CatSubtext)
                    DatabaseDateLines(databaseUpdated, now)
                }
                if (showSyncButton) {
                    PremiumActionButton(
                        label = stringResource(R.string.dashboard_sync_database),
                        icon = Icons.Default.Sync,
                        color = CatGreen,
                        onClick = heroAction?.takeIf { it.icon == Icons.Default.Sync }?.onClick ?: onSyncDatabase,
                        enabled = syncState !is SyncState.Syncing,
                        loading = syncState is SyncState.Syncing,
                        modifier = Modifier.widthIn(min = 154.dp),
                    )
                }
            }
        }
        GradientDivider()
        DashboardOutcomeSummary(
            blockedCalls = blockedCallsThisWeek,
            blockedTexts = blockedSmsThisWeek,
        )
        GradientDivider()
        val databaseValue =
            if (databaseCount != null && databaseCount > 0) {
                numberFormatter.format(databaseCount)
            } else {
                "—"
            }
        if (LocalDensity.current.fontScale >= 1.5f) {
            Column(modifier = Modifier.fillMaxWidth()) {
                DashboardReadinessMetric(
                    value = "${numberFormatter.format(requiredSetupComplete)}/${numberFormatter.format(requiredSetupTotal)}",
                    label = stringResource(R.string.dashboard_metric_core_setup),
                    icon = Icons.Default.Shield,
                    color = if (dashboardStatus.setupComplete) CatGreen else CatYellow,
                    horizontal = true,
                )
                GradientDivider()
                DashboardReadinessMetric(
                    value = numberFormatter.format(engineCount),
                    label = stringResource(R.string.dashboard_metric_engines),
                    icon = Icons.Default.Security,
                    color = CatGreen,
                    horizontal = true,
                )
                GradientDivider()
                DashboardReadinessMetric(
                    value = databaseValue,
                    label = stringResource(R.string.dashboard_metric_numbers),
                    icon = Icons.Default.Storage,
                    color = syncFreshnessColor(lastSync, lastSyncSource, strictOffline),
                    horizontal = true,
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DashboardReadinessMetric(
                    value = "${numberFormatter.format(requiredSetupComplete)}/${numberFormatter.format(requiredSetupTotal)}",
                    label = stringResource(R.string.dashboard_metric_core_setup),
                    icon = Icons.Default.Shield,
                    color = if (dashboardStatus.setupComplete) CatGreen else CatYellow,
                    modifier = Modifier.weight(1f),
                )
                Box(Modifier.width(1.dp).height(68.dp).background(CatMuted))
                DashboardReadinessMetric(
                    value = numberFormatter.format(engineCount),
                    label = stringResource(R.string.dashboard_metric_engines),
                    icon = Icons.Default.Security,
                    color = CatGreen,
                    modifier = Modifier.weight(1f),
                )
                Box(Modifier.width(1.dp).height(68.dp).background(CatMuted))
                DashboardReadinessMetric(
                    value = databaseValue,
                    label = stringResource(R.string.dashboard_metric_numbers),
                    icon = Icons.Default.Storage,
                    color = syncFreshnessColor(lastSync, lastSyncSource, strictOffline),
                    modifier = Modifier.weight(1f),
                )
            }
        }
        GradientDivider()
    }
}

@Composable
private fun DashboardReadinessMetric(
    value: String,
    label: String,
    icon: ImageVector,
    color: Color,
    modifier: Modifier = Modifier,
    horizontal: Boolean = false,
) {
    // One TalkBack stop per tile. Unmerged, TalkBack read every value in the row
    // first and then every label, so no number was paired with its label.
    if (horizontal) {
        Row(
            modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp).semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
            Text(
                value,
                modifier = Modifier.widthIn(min = 72.dp),
                style = MaterialTheme.typography.titleLarge,
                color = CatText,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            Text(
                label,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = CatSubtext,
                maxLines = 2,
            )
        }
    } else {
        Column(
            modifier = modifier.padding(horizontal = 8.dp, vertical = 4.dp).semantics(mergeDescendants = true) {},
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
            Text(value, style = MaterialTheme.typography.titleLarge, color = CatText, fontWeight = FontWeight.SemiBold)
            Text(
                label,
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodySmall,
                color = CatSubtext,
                maxLines = 2,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Suppress("CyclomaticComplexMethod", "LongMethod", "LongParameterList")
@Composable
internal fun DashboardSetupChecklistCard(
    dashboardStatus: DashboardStatusModel,
    corePermissionsReady: Boolean,
    syncState: SyncState,
    spamDatabaseReady: Boolean,
    spamCount: Int?,
    blockCallsEnabled: Boolean,
    callScreenerReady: Boolean,
    overlayGranted: Boolean,
    notificationsGranted: Boolean,
    notificationAccessNeeded: Boolean,
    @StringRes notificationAccessDetail: Int,
    onReviewPermissions: () -> Unit,
    onSyncDatabase: () -> Unit,
    onEnableCallScreener: (() -> Unit)?,
    onEnableOverlay: () -> Unit,
    onEnableNotifications: () -> Unit,
    onEnableNotificationAccess: () -> Unit,
    lockScreenCallBroken: Boolean = false,
    onAllowPhone: () -> Unit = {},
) {
    val numberFormatter = remember { NumberFormat.getIntegerInstance() }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        SectionHeader(
            stringResource(R.string.dashboard_protection_checks),
            if (dashboardStatus.setupComplete) CatGreen else CatYellow,
        )
        Spacer(Modifier.height(4.dp))
        SetupChecklistRow(
            icon = Icons.Default.Security,
            title = stringResource(R.string.dashboard_setup_phone_messages_title),
            detail =
                if (corePermissionsReady) {
                    stringResource(R.string.dashboard_permissions_ready_detail)
                } else {
                    stringResource(R.string.dashboard_permissions_required_short)
                },
            ready = corePermissionsReady,
            accentColor = CatGreen,
            actionLabel = if (corePermissionsReady) null else stringResource(R.string.dashboard_action_review),
            onAction = if (corePermissionsReady) null else onReviewPermissions,
        )
        GradientDivider()
        SetupChecklistRow(
            icon = Icons.AutoMirrored.Filled.PhoneCallback,
            title = stringResource(R.string.dashboard_setup_call_screener_title),
            detail =
                when {
                    !blockCallsEnabled -> stringResource(R.string.dashboard_screener_optional_short)
                    callScreenerReady -> stringResource(R.string.dashboard_screener_ready_short)
                    else -> stringResource(R.string.dashboard_screener_needed_short)
                },
            ready = !blockCallsEnabled || callScreenerReady,
            accentColor = CatGreen,
            actionLabel =
                if (!blockCallsEnabled || callScreenerReady || onEnableCallScreener == null) {
                    null
                } else {
                    stringResource(R.string.dashboard_enable_call_screening)
                },
            onAction = if (!blockCallsEnabled || callScreenerReady) null else onEnableCallScreener,
        )
        GradientDivider()
        SetupChecklistRow(
            icon = Icons.Default.Storage,
            title = stringResource(R.string.dashboard_setup_database_title),
            detail =
                when {
                    syncState is SyncState.Syncing -> {
                        stringResource(R.string.dashboard_database_syncing_short)
                    }

                    spamDatabaseReady -> {
                        spamCount?.let { pluralStringResource(R.plurals.dashboard_database_ready_detail, it, numberFormatter.format(it)) }.orEmpty()
                    }

                    else -> {
                        stringResource(R.string.dashboard_database_needed_short)
                    }
                },
            ready = spamDatabaseReady,
            accentColor = CatGreen,
            actionLabel = if (spamDatabaseReady) null else stringResource(R.string.dashboard_sync),
            onAction = if (spamDatabaseReady) null else onSyncDatabase,
        )
        // Someone counts on these buttons in an emergency, so the row isn't one of the optional extras.
        if (lockScreenCallBroken) {
            GradientDivider()
            SetupChecklistRow(
                icon = Icons.Default.PhoneDisabled,
                title = stringResource(R.string.settings_lock_screen_call),
                detail = stringResource(R.string.settings_lock_screen_call_permission),
                ready = false,
                accentColor = CatRed,
                actionLabel = stringResource(R.string.dashboard_allow_phone),
                onAction = onAllowPhone,
            )
        }
        if (!overlayGranted || !notificationsGranted || notificationAccessNeeded) {
            GradientDivider(modifier = Modifier.padding(top = 2.dp))
            Text(
                text = stringResource(R.string.dashboard_optional_extras),
                style = MaterialTheme.typography.labelMedium,
                color = CatOverlay,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 8.dp),
            )
            if (!overlayGranted) {
                SetupChecklistRow(
                    icon = Icons.Default.Layers,
                    title = stringResource(R.string.dashboard_setup_overlay_title),
                    detail = stringResource(R.string.dashboard_overlay_needed_short),
                    ready = false,
                    accentColor = CatTeal,
                    actionLabel = stringResource(R.string.dashboard_enable_overlay),
                    onAction = onEnableOverlay,
                )
            }
            if (!notificationsGranted) {
                if (!overlayGranted) GradientDivider()
                SetupChecklistRow(
                    icon = Icons.Default.Notifications,
                    title = stringResource(R.string.dashboard_setup_notifications_title),
                    detail = stringResource(R.string.dashboard_notifications_needed_short),
                    ready = false,
                    accentColor = CatBlue,
                    actionLabel = stringResource(R.string.dashboard_enable_notifications),
                    onAction = onEnableNotifications,
                )
            }
            if (notificationAccessNeeded) {
                if (!overlayGranted || !notificationsGranted) GradientDivider()
                SetupChecklistRow(
                    icon = Icons.Default.Notifications,
                    title = stringResource(R.string.dashboard_setup_notification_access_title),
                    detail = stringResource(notificationAccessDetail),
                    ready = false,
                    accentColor = CatMauve,
                    actionLabel = stringResource(R.string.dashboard_enable_notification_access),
                    onAction = onEnableNotificationAccess,
                )
            }
        }
    }
}

@Composable
internal fun DashboardOutcomeSummary(
    blockedCalls: Int,
    blockedTexts: Int,
) {
    val numberFormatter = remember { NumberFormat.getIntegerInstance() }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader(stringResource(R.string.dashboard_outcome_title), CatSubtext)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DashboardOutcomeMetric(
                modifier = Modifier.weight(1f),
                value = numberFormatter.format(blockedCalls),
                label = stringResource(R.string.dashboard_outcome_calls),
                icon = Icons.Default.PhoneDisabled,
                color = CatRed,
            )
            Box(Modifier.width(1.dp).height(54.dp).background(CatMuted))
            DashboardOutcomeMetric(
                modifier = Modifier.weight(1f),
                value = numberFormatter.format(blockedTexts),
                label = stringResource(R.string.dashboard_outcome_texts),
                icon = Icons.Default.SpeakerNotesOff,
                color = CatMauve,
            )
        }
    }
}

@Composable
private fun DashboardOutcomeMetric(
    modifier: Modifier,
    value: String,
    label: String,
    icon: ImageVector,
    color: Color,
) {
    Row(
        modifier = modifier.padding(horizontal = 8.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(28.dp))
        Column {
            Text(value, style = MaterialTheme.typography.headlineMedium, color = CatText, fontWeight = FontWeight.SemiBold)
            Text(label, style = MaterialTheme.typography.bodyMedium, color = CatSubtext)
        }
    }
}

// This week's count lives in the outcome summary above, split into calls and
// texts, so this card carries only today and the running total.
@Composable
internal fun DashboardStatsRow(
    totalBlocked: Int,
    blockedToday: Int,
) {
    PremiumCard(modifier = Modifier.fillMaxWidth(), accentColor = CatRed) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatCard(
                modifier = Modifier.weight(1f),
                title = stringResource(R.string.dashboard_stat_today),
                value = blockedToday,
                icon = Icons.Default.Today,
                color = CatRed,
            )
            Box(Modifier.width(1.dp).height(72.dp).background(CatMuted))
            StatCard(
                modifier = Modifier.weight(1f),
                title = stringResource(R.string.dashboard_stat_total),
                value = totalBlocked,
                icon = Icons.Default.Block,
                color = CatPeach,
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun SetupChecklistRow(
    icon: ImageVector,
    title: String,
    detail: String,
    ready: Boolean,
    accentColor: Color,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PremiumIconTile(
            icon = icon,
            color = accentColor,
            size = 42.dp,
            iconSize = 22.dp,
            showContainer = true,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = CatSubtext,
                maxLines = 2,
            )
        }
        when {
            ready -> {
                SetupStateBadge(stringResource(R.string.dashboard_status_ready), CatGreen)
            }

            actionLabel != null && onAction != null -> {
                PremiumCompactButton(
                    label = actionLabel,
                    icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    color = accentColor,
                    onClick = onAction,
                )
            }

            else -> {
                SetupStateBadge(stringResource(R.string.dashboard_status_needed), CatYellow)
            }
        }
    }
}

@Composable
private fun SetupStateBadge(
    label: String,
    color: Color,
) {
    Text(
        text = label,
        color = color,
        modifier = Modifier.wrapContentWidth(),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
    )
}

/**
 * "Expecting a call": Start offers an hour, three hours or until midnight;
 * while the window runs the row says when it ends and offers End now.
 */
@Composable
internal fun ExpectingCallRow(
    until: Long,
    onStart: (ExpectingCall.Length) -> Unit,
    onEnd: () -> Unit,
) {
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // Recompose when the window runs out so the row turns back by itself.
    LaunchedEffect(until) {
        now = System.currentTimeMillis()
        if (until > now) {
            delay(until - now)
            now = System.currentTimeMillis()
        }
    }
    val active = until > now
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        DashboardActionRow(
            icon = Icons.Default.PhoneInTalk,
            title = stringResource(R.string.expecting_call_title),
            subtitle =
                if (active) {
                    stringResource(R.string.expecting_call_active, DateFormat.getTimeFormat(context).format(Date(until)))
                } else {
                    stringResource(R.string.expecting_call_subtitle)
                },
            accentColor = CatYellow,
            actionLabel = stringResource(if (active) R.string.expecting_call_end else R.string.expecting_call_start),
            loading = false,
            enabled = true,
        ) {
            if (active) onEnd() else menuOpen = true
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            ExpectingCall.Length.entries.forEach { length ->
                DropdownMenuItem(
                    text = { Text(stringResource(length.labelRes())) },
                    onClick = {
                        menuOpen = false
                        onStart(length)
                    },
                )
            }
        }
    }
}

internal fun ExpectingCall.Length.labelRes(): Int =
    when (this) {
        ExpectingCall.Length.ONE_HOUR -> R.string.expecting_call_one_hour
        ExpectingCall.Length.THREE_HOURS -> R.string.expecting_call_three_hours
        ExpectingCall.Length.UNTIL_MIDNIGHT -> R.string.expecting_call_until_midnight
    }

@Composable
internal fun DashboardActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accentColor: Color,
    actionLabel: String,
    loading: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PremiumIconTile(icon = icon, color = accentColor)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = CatSubtext)
        }
        PremiumActionButton(
            label = actionLabel,
            icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            color = accentColor,
            onClick = onClick,
            enabled = enabled,
            loading = loading,
        )
    }
}

/**
 * A wall clock that re-emits every minute so relative-time labels and the
 * sync-freshness color advance while the dashboard stays open, instead of
 * freezing at composition time.
 */
@Composable
internal fun rememberNowTick(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            now = System.currentTimeMillis()
        }
    }
    return now
}

@Composable
internal fun relativeTimeText(timestamp: Long): String = relativeTimeSpan(timestamp, rememberNowTick()) ?: stringResource(R.string.dashboard_time_just_now)

@Composable
internal fun syncFreshnessColor(
    lastSync: Long,
    lastSyncSource: String,
    strictOffline: Boolean,
): Color {
    val now = rememberNowTick()
    if (strictOffline) return CatBlue
    if (lastSyncSource == SpamRepository.SYNC_SOURCE_BUNDLED) return CatBlue
    if (lastSync <= 0L) return CatYellow
    val ago = now - lastSync
    return when {
        ago < 86_400_000 -> CatGreen
        ago < 172_800_000 -> CatYellow
        else -> CatRed
    }
}

internal data class HeroAction(
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
)

internal fun openAppSettings(context: Context) {
    context.startActivitySafely(
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}"),
        ),
    )
}

@Composable
fun QuickToggle(
    icon: ImageVector,
    label: String,
    checked: Boolean,
    note: String? = null,
    onChanged: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val tintColor = if (checked) CatGreen else CatSubtext
    // Row-level toggleable so TalkBack reads "Block calls, switch, on" as one
    // node (the app's two most important controls were previously unlabeled).
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .toggleable(
                    value = checked,
                    role = Role.Switch,
                    onValueChange = {
                        hapticTick(context)
                        onChanged(it)
                    },
                ).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PremiumIconTile(icon = icon, color = tintColor, size = 38.dp, iconSize = 19.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(label, fontWeight = FontWeight.Medium)
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CatPeach) }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors =
                SwitchDefaults.colors(
                    checkedTrackColor = CatGreen,
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                ),
        )
    }
}

/** From this font scale on, Home gives text the width that icons and a third column take. */
private const val LARGE_TEXT_SCALE = 1.5f

private val LEVEL_GAP = 8.dp
private val LEVEL_PADDING = 4.dp
private const val MAX_LEVEL_COLUMNS = 3

/** As many columns, three at most, as leave room for the longest word of [labels], so no word is broken or cut off. */
@Composable
private fun levelColumns(
    labels: List<String>,
    width: Dp,
): Int {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
    return remember(measurer, density, style, labels, width) {
        val longest = labels.flatMap { it.split(' ') }.maxOf { measurer.measure(it, style).size.width }
        val needed = with(density) { longest.toDp() } + LEVEL_PADDING * 2 + 1.dp
        (MAX_LEVEL_COLUMNS downTo 2).firstOrNull { columns -> (width - LEVEL_GAP * (columns - 1)) / columns >= needed } ?: 1
    }
}

/** The six protection levels. Each row is as tall as its tallest label, so large text wraps instead of being cut off. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProtectionLevels(
    displayed: BlockingProfiles.Profile?,
    onSelect: (BlockingProfiles.Profile) -> Unit,
    modifier: Modifier = Modifier,
) {
    val levels =
        listOf(
            BlockingProfiles.Profile.WORK to CatGreen,
            BlockingProfiles.Profile.MAX to CatRed,
            BlockingProfiles.Profile.CONTACTS_ONLY to CatBlue,
            BlockingProfiles.Profile.PERSONAL to CatGreen,
            BlockingProfiles.Profile.SLEEP to CatMauve,
            BlockingProfiles.Profile.OFF to CatOverlay,
        )
    val labels = levels.map { (level, _) -> stringResource(level.labelRes) }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(LEVEL_GAP),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            maxItemsInEachRow = levelColumns(labels, maxWidth),
        ) {
            levels.forEachIndexed { index, (level, color) ->
                ProfileChip(Modifier.weight(1f).fillMaxRowHeight(), labels[index], color, displayed == level) { onSelect(level) }
            }
        }
    }
}

@Composable
fun ProfileChip(
    modifier: Modifier,
    label: String,
    color: Color,
    isActive: Boolean = false,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    TextButton(
        onClick = {
            hapticConfirm(context)
            onClick()
        },
        // Expose the active profile as a selection state — it was conveyed only
        // by border/tint/check, invisible to TalkBack on the mode-selection row.
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .border(1.dp, if (isActive) color else CatMuted, RoundedCornerShape(ShapeSm))
                .semantics { selected = isActive },
        shape = RoundedCornerShape(ShapeSm),
        contentPadding = PaddingValues(LEVEL_PADDING),
        colors =
            ButtonDefaults.textButtonColors(
                contentColor = color,
                containerColor = if (isActive) color.copy(alpha = 0.12f) else Color.Transparent,
            ),
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

@Composable
fun StatCard(
    modifier: Modifier,
    title: String,
    value: Int,
    icon: ImageVector,
    color: Color,
) {
    val animatedValue by animateIntAsState(
        targetValue = value,
        animationSpec = tween(800, easing = FastOutSlowInEasing),
        label = "counter",
    )

    Column(
        modifier = modifier.padding(horizontal = 8.dp, vertical = 10.dp).semantics(mergeDescendants = true) {},
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(21.dp))
        Text(
            NumberFormat.getIntegerInstance().format(animatedValue),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = CatText,
        )
        Text(title, style = MaterialTheme.typography.bodySmall, color = CatSubtext, textAlign = TextAlign.Center)
    }
}
