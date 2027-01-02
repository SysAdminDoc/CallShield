@file:Suppress("TooManyFunctions", "ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.settings

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.PhoneCallback
import androidx.compose.material.icons.automirrored.filled.TextSnippet
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.MeetingModeRegistry
import com.sysadmindoc.callshield.data.NotificationScreeningSources
import com.sysadmindoc.callshield.data.PushAlertRegistry
import com.sysadmindoc.callshield.data.RegulatoryPrefix
import com.sysadmindoc.callshield.data.repository.ANSWERED_CALLER_THRESHOLD_MAX
import com.sysadmindoc.callshield.data.repository.ANSWERED_CALLER_THRESHOLD_MIN
import com.sysadmindoc.callshield.data.repository.ANSWERED_CALLER_WINDOW_DAYS_MAX
import com.sysadmindoc.callshield.data.repository.ANSWERED_CALLER_WINDOW_DAYS_MIN
import com.sysadmindoc.callshield.data.repository.DB_PREFIX_MIN_MATCHES_MAX
import com.sysadmindoc.callshield.data.repository.DB_PREFIX_MIN_MATCHES_MIN
import com.sysadmindoc.callshield.data.repository.EMERGENCY_CALLBACK_WINDOW_MINUTES_MAX
import com.sysadmindoc.callshield.data.repository.EMERGENCY_CALLBACK_WINDOW_MINUTES_MIN
import com.sysadmindoc.callshield.data.repository.FREQ_THRESHOLD_MAX
import com.sysadmindoc.callshield.data.repository.FREQ_THRESHOLD_MIN
import com.sysadmindoc.callshield.service.ProtectionHold
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.SyncState
import com.sysadmindoc.callshield.ui.theme.*
import com.sysadmindoc.callshield.util.CallerVerification
import com.sysadmindoc.callshield.util.launchViewUrlSafely
import com.sysadmindoc.callshield.util.startActivitySafely

private const val OPENPHISH_TERMS_URL = "https://openphish.com/terms.html"

/** The checks that decide whether a call or text is spam. */
@Composable
internal fun DetectionSettings(viewModel: MainViewModel) {
    val context = LocalContext.current
    val stirShaken by viewModel.stirShakenEnabled.collectAsStateWithLifecycle()
    val stirTrustedAllow by viewModel.stirTrustedAllowEnabled.collectAsStateWithLifecycle()
    val contactVerifyWarning by viewModel.contactVerifyWarningEnabled.collectAsStateWithLifecycle()
    val answeredCallerTrust by viewModel.answeredCallerTrustEnabled.collectAsStateWithLifecycle()
    val answeredCallerThreshold by viewModel.answeredCallerThreshold.collectAsStateWithLifecycle()
    val answeredCallerWindowDays by viewModel.answeredCallerWindowDays.collectAsStateWithLifecycle()
    val emergencyCallbackGrace by viewModel.emergencyCallbackGraceEnabled.collectAsStateWithLifecycle()
    val emergencyCallbackWindowMinutes by viewModel.emergencyCallbackWindowMinutes.collectAsStateWithLifecycle()
    val neighborSpoof by viewModel.neighborSpoofEnabled.collectAsStateWithLifecycle()
    val heuristics by viewModel.heuristicsEnabled.collectAsStateWithLifecycle()
    val smsContent by viewModel.smsContentEnabled.collectAsStateWithLifecycle()
    val hold by viewModel.protectionHold.collectAsStateWithLifecycle()
    val smsBurst by viewModel.smsBurstEnabled.collectAsStateWithLifecycle()
    val remoteUrlLookup by viewModel.remoteUrlLookupEnabled.collectAsStateWithLifecycle()
    val liveCallerEnrichment by viewModel.liveCallerEnrichmentEnabled.collectAsStateWithLifecycle()
    val phoneBlockLookup by viewModel.phoneBlockLookupEnabled.collectAsStateWithLifecycle()
    val strictOffline by viewModel.strictOfflineEnabled.collectAsStateWithLifecycle()
    val freqEscalation by viewModel.freqEscalationEnabled.collectAsStateWithLifecycle()
    val freqThreshold by viewModel.freqThreshold.collectAsStateWithLifecycle()
    val mlScorer by viewModel.mlScorerEnabled.collectAsStateWithLifecycle()
    val dbPrefixExpansion by viewModel.dbPrefixExpansionEnabled.collectAsStateWithLifecycle()
    val dbPrefixMinMatches by viewModel.dbPrefixMinMatches.collectAsStateWithLifecycle()
    val rcsFilter by viewModel.rcsFilterEnabled.collectAsStateWithLifecycle()
    val notificationMessageCapabilityStatus by viewModel.notificationMessageCapabilityStatus.collectAsStateWithLifecycle()
    val notificationScreeningPackages by viewModel.notificationScreeningPackages.collectAsStateWithLifecycle()
    val pushAlertEnabled by viewModel.pushAlertEnabled.collectAsStateWithLifecycle()
    val pushAlertDisabledPackages by viewModel.pushAlertDisabledPackages.collectAsStateWithLifecycle()
    var showPushAlertSources by rememberSaveable { mutableStateOf(false) }
    var showNotificationScreeningSources by rememberSaveable { mutableStateOf(false) }
    // Below Android 11 no call carries the carrier's verdict, so every STIR row reads off and locked.
    val stirSupported = remember { CallerVerification.supported() }
    val stirNote = if (stirSupported) null else stringResource(R.string.settings_stir_needs_android_11)
    SettingsCard(stringResource(R.string.settings_detection_engines)) {
        SettingsToggle(
            stringResource(R.string.settings_stir_shaken),
            stringResource(R.string.settings_stir_shaken_desc),
            Icons.Default.VerifiedUser,
            stirShaken,
            note = stirNote,
            enabled = stirSupported,
        ) { viewModel.setStirShaken(it) }
        GradientDivider()
        SettingsToggle(
            stringResource(R.string.settings_stir_trusted_allow),
            stringResource(R.string.settings_stir_trusted_allow_desc),
            Icons.Default.VerifiedUser,
            stirTrustedAllow,
            note = stirNote,
            enabled = stirSupported,
        ) { viewModel.setStirTrustedAllow(it) }
        GradientDivider()
        SettingsToggle(
            stringResource(R.string.settings_contact_verify_warning),
            stringResource(R.string.settings_contact_verify_warning_desc),
            Icons.Default.VerifiedUser,
            contactVerifyWarning,
            note = stirNote,
            enabled = stirSupported,
        ) { viewModel.setContactVerifyWarning(it) }
        GradientDivider()
        AnsweredCallerTrustSettings(
            enabled = answeredCallerTrust,
            threshold = answeredCallerThreshold,
            windowDays = answeredCallerWindowDays,
            onEnabledChange = viewModel::setAnsweredCallerTrust,
            onThresholdChange = viewModel::setAnsweredCallerThreshold,
            onWindowDaysChange = viewModel::setAnsweredCallerWindowDays,
        )
        GradientDivider()
        SettingsToggle(
            stringResource(R.string.settings_emergency_callback_grace),
            stringResource(R.string.settings_emergency_callback_grace_desc),
            Icons.Default.Emergency,
            emergencyCallbackGrace,
            onCheckedChange = viewModel::setEmergencyCallbackGrace,
        )
        if (emergencyCallbackGrace) {
            Spacer(Modifier.height(8.dp))
            SettingsNumberStepper(
                label = stringResource(R.string.settings_emergency_callback_window),
                valueText =
                    pluralStringResource(
                        R.plurals.settings_emergency_callback_window_value,
                        emergencyCallbackWindowMinutes,
                        emergencyCallbackWindowMinutes,
                    ),
                value = emergencyCallbackWindowMinutes,
                minValue = EMERGENCY_CALLBACK_WINDOW_MINUTES_MIN,
                maxValue = EMERGENCY_CALLBACK_WINDOW_MINUTES_MAX,
                step = EMERGENCY_CALLBACK_WINDOW_MINUTES_STEP,
                onValueChange = viewModel::setEmergencyCallbackWindowMinutes,
            )
        }
        GradientDivider()
        SettingsToggle(stringResource(R.string.settings_neighbor_spoofing), stringResource(R.string.settings_neighbor_spoofing_desc), Icons.Default.NearMe, neighborSpoof) { viewModel.setNeighborSpoof(it) }
        GradientDivider()
        SettingsToggle(stringResource(R.string.settings_heuristic_analysis), stringResource(R.string.settings_heuristic_analysis_desc), Icons.Default.Psychology, heuristics) { viewModel.setHeuristics(it) }
        GradientDivider()
        val contentHeld = ProtectionHold.Switch.SMS_CONTENT in hold.switchesOff
        SettingsToggle(
            stringResource(R.string.settings_sms_content),
            stringResource(R.string.settings_sms_content_desc),
            Icons.AutoMirrored.Filled.TextSnippet,
            smsContent && !contentHeld,
            note = heldNote(hold, contentHeld),
        ) { viewModel.setSmsContent(it) }
        GradientDivider()
        SettingsToggle(
            stringResource(R.string.settings_remote_url_lookup),
            stringResource(R.string.settings_remote_url_lookup_desc),
            Icons.Default.Security,
            remoteUrlLookup,
        ) { viewModel.setRemoteUrlLookup(it) }
        TextButton(onClick = { context.launchViewUrlSafely(OPENPHISH_TERMS_URL) }) {
            Text(stringResource(R.string.settings_openphish_terms), color = CatBlue)
        }
        GradientDivider()
        SettingsToggle(
            stringResource(R.string.settings_live_caller_enrichment),
            stringResource(R.string.settings_live_caller_enrichment_desc),
            Icons.Default.TravelExplore,
            liveCallerEnrichment,
        ) { viewModel.setLiveCallerEnrichment(it) }
        // #77: a second source, asked by the live check above and by Check sources on a number's page.
        SettingsToggle(
            stringResource(R.string.settings_phoneblock_lookup),
            stringResource(R.string.settings_phoneblock_lookup_desc),
            Icons.Default.Public,
            phoneBlockLookup,
        ) { viewModel.setPhoneBlockLookup(it) }
        GradientDivider()
        SettingsToggle(
            stringResource(R.string.settings_strict_offline),
            stringResource(R.string.settings_strict_offline_desc),
            Icons.Default.CloudOff,
            strictOffline,
        ) { viewModel.setStrictOffline(it) }
        if (strictOffline) UpdateListsOnceRow(viewModel)
        GradientDivider()
        SettingsToggle(
            stringResource(R.string.settings_sms_burst),
            stringResource(R.string.settings_sms_burst_desc),
            Icons.Default.SmsFailed,
            smsBurst,
        ) { viewModel.setSmsBurst(it) }
        GradientDivider()
        SettingsToggle(
            stringResource(R.string.settings_repeat_caller),
            stringResource(R.string.settings_repeat_caller_desc, freqThreshold),
            Icons.Default.Repeat,
            freqEscalation,
        ) { viewModel.setFreqEscalation(it) }
        if (freqEscalation) {
            Spacer(Modifier.height(8.dp))
            SettingsNumberStepper(
                label = stringResource(R.string.settings_repeat_caller_threshold),
                valueText =
                    pluralStringResource(
                        R.plurals.settings_repeat_caller_threshold_value,
                        freqThreshold,
                        freqThreshold,
                    ),
                value = freqThreshold,
                minValue = FREQ_THRESHOLD_MIN,
                maxValue = FREQ_THRESHOLD_MAX,
                onValueChange = { viewModel.setFreqThreshold(it) },
            )
        }
        GradientDivider()
        SettingsToggle(stringResource(R.string.settings_ml_scorer), stringResource(R.string.settings_ml_scorer_desc), Icons.Default.SmartToy, mlScorer) { viewModel.setMlScorer(it) }
        GradientDivider()
        SettingsToggle(
            stringResource(R.string.settings_db_prefix_expansion),
            stringResource(R.string.settings_db_prefix_expansion_desc),
            Icons.AutoMirrored.Filled.CallSplit,
            dbPrefixExpansion,
        ) { viewModel.setDbPrefixExpansion(it) }
        if (dbPrefixExpansion) {
            Spacer(Modifier.height(8.dp))
            SettingsNumberStepper(
                label = stringResource(R.string.settings_db_prefix_min_matches),
                valueText =
                    pluralStringResource(
                        R.plurals.settings_db_prefix_min_matches_value,
                        dbPrefixMinMatches,
                        dbPrefixMinMatches,
                    ),
                value = dbPrefixMinMatches,
                minValue = DB_PREFIX_MIN_MATCHES_MIN,
                maxValue = DB_PREFIX_MIN_MATCHES_MAX,
                onValueChange = { viewModel.setDbPrefixMinMatches(it) },
            )
        }
        GradientDivider()
        SettingsToggle(stringResource(R.string.settings_rcs_filter), stringResource(R.string.settings_rcs_filter_desc), Icons.Default.MarkChatRead, rcsFilter) { viewModel.setRcsFilter(it) }
        if (rcsFilter) {
            MessageCapabilityStatusRow(
                title = stringResource(R.string.settings_notification_capability_status),
                status = notificationMessageCapabilityStatus,
            )
            Spacer(Modifier.height(4.dp))
            PremiumActionButton(
                label = stringResource(R.string.settings_notification_screening_sources),
                icon = Icons.Default.Tune,
                color = CatMauve,
                onClick = { showNotificationScreeningSources = true },
                modifier = Modifier.settingsSearchRow(stringResource(R.string.settings_notification_screening_sources)).fillMaxWidth(),
                outlined = true,
            )
            // Counts only apps on this phone: a source that isn't installed
            // screens nothing, whatever its saved switch says (#63).
            val screeningInstalled =
                rememberInstalledPackages(NotificationScreeningSources.packageNames, showNotificationScreeningSources)
            if (screeningInstalled != null) {
                Text(
                    stringResource(
                        R.string.settings_notification_screening_sources_count,
                        screeningInstalled.count { it in notificationScreeningPackages },
                        screeningInstalled.size,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = CatSubtext,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
            PremiumActionButton(
                label = stringResource(R.string.settings_grant_notification_access),
                icon = Icons.Default.NotificationsActive,
                color = CatMauve,
                onClick = { context.startActivitySafely(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
                modifier = Modifier.fillMaxWidth(),
                outlined = true,
            )
        }
        GradientDivider()
        // A3: Push-alert bridge — notification-backed allow-through for
        // unknown callers. Shares the notification-listener grant with
        // the RCS filter, so we show the same "Grant notification access"
        // shortcut when this is on without the permission.
        SettingsToggle(
            stringResource(R.string.settings_push_alert),
            stringResource(R.string.settings_push_alert_desc),
            Icons.Default.NotificationsActive,
            pushAlertEnabled,
        ) { viewModel.setPushAlert(it) }
        if (pushAlertEnabled) {
            // Installed apps only, the same as the sheet's own count (#63).
            val alertInstalled = rememberInstalledPackages(PushAlertRegistry.ALERT_SOURCE_PACKAGES, showPushAlertSources)
            Spacer(Modifier.height(4.dp))
            PremiumActionButton(
                label = stringResource(R.string.settings_push_alert_sources),
                icon = Icons.Default.Tune,
                color = CatMauve,
                onClick = { showPushAlertSources = true },
                modifier = Modifier.settingsSearchRow(stringResource(R.string.settings_push_alert_sources)).fillMaxWidth(),
                outlined = true,
            )
            if (alertInstalled != null) {
                Text(
                    stringResource(
                        R.string.settings_push_alert_sources_count,
                        alertInstalled.count { it !in pushAlertDisabledPackages },
                        alertInstalled.size,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = CatSubtext,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
    }

    // A3 allowlist editor — modal sheet only mounts when requested so
    // the PackageManager lookup inside runs lazily.
    if (showPushAlertSources) {
        PushAlertSourcesSheet(
            disabledPackages = pushAlertDisabledPackages,
            onToggle = { pkg, allowed -> viewModel.setPushAlertPackageAllowed(pkg, allowed) },
            onReset = viewModel::resetPushAlertPackages,
            onDismiss = { showPushAlertSources = false },
        )
    }

    if (showNotificationScreeningSources) {
        NotificationScreeningSourcesSheet(
            enabledPackages = notificationScreeningPackages,
            onToggle = viewModel::setNotificationScreeningPackage,
            onReset = viewModel::resetNotificationScreeningPackages,
            onDismiss = { showNotificationScreeningSources = false },
        )
    }
}

/** Meeting mode and its app picker. */
@Composable
internal fun MeetingModeSection(
    viewModel: MainViewModel,
    notificationAccessGranted: Boolean,
) {
    val context = LocalContext.current
    val meetingModeEnabled by viewModel.meetingModeEnabled.collectAsStateWithLifecycle()
    val meetingModeApps by viewModel.meetingModeApps.collectAsStateWithLifecycle()
    var showMeetingApps by rememberSaveable { mutableStateOf(false) }
    // A picked app that's since been removed can't start a meeting, so it
    // isn't counted (#63). Until the lookup lands, the saved picks stand in.
    val meetingInstalled = rememberInstalledPackages(MeetingModeRegistry.MEETING_APPS.keys, showMeetingApps)
    val pickedCount = meetingInstalled?.count { it in meetingModeApps } ?: meetingModeApps.size
    val calendar = rememberMeetingCalendar(viewModel)
    MeetingModeSettings(
        enabled = meetingModeEnabled,
        selectedCount = pickedCount,
        notificationAccessGranted = notificationAccessGranted,
        onEnabledChange = { enabled ->
            viewModel.setMeetingMode(enabled)
            // With no app picked and no calendar, nothing happens, so ask right away.
            if (enabled && pickedCount == 0 && !calendar.on) showMeetingApps = true
        },
        onChooseApps = { showMeetingApps = true },
        onGrantAccess = { context.startActivitySafely(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
        calendar = calendar,
    )

    if (showMeetingApps) {
        MeetingAppsSheet(
            selectedPackages = meetingModeApps,
            onToggle = viewModel::setMeetingModeApp,
            onDismiss = { showMeetingApps = false },
        )
    }
}

@Composable
internal fun PowerModeSettings(viewModel: MainViewModel) {
    val aggressiveMode by viewModel.aggressiveModeEnabled.collectAsStateWithLifecycle()
    SettingsCard(stringResource(R.string.settings_power_mode)) {
        SettingsToggle(stringResource(R.string.settings_aggressive_blocking), stringResource(R.string.settings_aggressive_blocking_desc), Icons.Default.Security, aggressiveMode, tintColor = CatRed) { viewModel.setAggressiveMode(it) }
    }
}

@Composable
@Suppress("FunctionNaming", "LongParameterList")
internal fun AnsweredCallerTrustSettings(
    enabled: Boolean,
    threshold: Int,
    windowDays: Int,
    onEnabledChange: (Boolean) -> Unit,
    onThresholdChange: (Int) -> Unit,
    onWindowDaysChange: (Int) -> Unit,
) {
    Column {
        SettingsToggle(
            stringResource(R.string.settings_answered_caller_trust),
            stringResource(R.string.settings_answered_caller_trust_desc),
            Icons.AutoMirrored.Filled.PhoneCallback,
            enabled,
            toggleTag = SETTINGS_ANSWERED_CALLER_TOGGLE_TAG,
            onCheckedChange = onEnabledChange,
        )
        if (enabled) {
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsNumberStepper(
                    label = stringResource(R.string.settings_answered_caller_threshold),
                    valueText =
                        pluralStringResource(
                            R.plurals.settings_answered_caller_threshold_value,
                            threshold,
                            threshold,
                        ),
                    value = threshold,
                    minValue = ANSWERED_CALLER_THRESHOLD_MIN,
                    maxValue = ANSWERED_CALLER_THRESHOLD_MAX,
                    onValueChange = onThresholdChange,
                )
                SettingsNumberStepper(
                    label = stringResource(R.string.settings_answered_caller_window),
                    valueText =
                        pluralStringResource(
                            R.plurals.settings_answered_caller_window_value,
                            windowDays,
                            windowDays,
                        ),
                    value = windowDays,
                    minValue = ANSWERED_CALLER_WINDOW_DAYS_MIN,
                    maxValue = ANSWERED_CALLER_WINDOW_DAYS_MAX,
                    onValueChange = onWindowDaysChange,
                )
            }
        }
    }
}

internal const val EMERGENCY_CALLBACK_WINDOW_MINUTES_STEP = 15

@Composable
internal fun MeetingModeSettings(
    enabled: Boolean,
    selectedCount: Int,
    notificationAccessGranted: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onChooseApps: () -> Unit,
    onGrantAccess: () -> Unit,
    calendar: MeetingCalendar = MeetingCalendar(),
) {
    // With calendar events on, meeting mode works with no app picked.
    val calendarOnly = calendar.on && selectedCount == 0
    SettingsCard(stringResource(R.string.settings_meeting_mode)) {
        SettingsToggle(
            stringResource(R.string.settings_meeting_mode_toggle),
            stringResource(R.string.settings_meeting_mode_desc),
            Icons.Default.VideoCall,
            enabled,
            toggleTag = SETTINGS_MEETING_MODE_TOGGLE_TAG,
            onCheckedChange = onEnabledChange,
        )
        if (enabled) {
            Spacer(Modifier.height(4.dp))
            PremiumActionButton(
                label = stringResource(R.string.settings_meeting_mode_apps),
                icon = Icons.Default.Tune,
                color = CatMauve,
                onClick = onChooseApps,
                modifier = Modifier.settingsSearchRow(stringResource(R.string.settings_meeting_mode_apps)).fillMaxWidth(),
                outlined = true,
            )
            if (!calendarOnly) {
                Text(
                    if (selectedCount == 0) {
                        stringResource(R.string.settings_meeting_mode_apps_none)
                    } else {
                        pluralStringResource(R.plurals.settings_meeting_mode_apps_count, selectedCount, selectedCount)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selectedCount == 0) CatPeach else CatSubtext,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
            if (!notificationAccessGranted && !calendarOnly) {
                Text(
                    stringResource(R.string.settings_meeting_mode_needs_access),
                    style = MaterialTheme.typography.labelSmall,
                    color = CatPeach,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                )
                PremiumActionButton(
                    label = stringResource(R.string.settings_grant_notification_access),
                    icon = Icons.Default.NotificationsActive,
                    color = CatMauve,
                    onClick = onGrantAccess,
                    modifier = Modifier.fillMaxWidth(),
                    outlined = true,
                )
            }
            Spacer(Modifier.height(4.dp))
            MeetingCalendarToggle(calendar)
        }
    }
}

@Composable
internal fun RegulatoryPrefixSettings(
    enabled: Set<RegulatoryPrefix>,
    onToggle: (RegulatoryPrefix, Boolean) -> Unit,
) {
    SettingsCard(stringResource(R.string.settings_regulatory_prefixes)) {
        Text(
            stringResource(R.string.settings_regulatory_prefixes_desc),
            style = MaterialTheme.typography.bodySmall,
            color = CatSubtext,
            modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
        )
        RegulatoryPrefix.entries.forEachIndexed { index, prefix ->
            if (index > 0) GradientDivider()
            SettingsToggle(
                stringResource(prefix.titleRes),
                stringResource(prefix.summaryRes),
                if (prefix.allows) Icons.Default.VerifiedUser else Icons.Default.Campaign,
                prefix in enabled,
                toggleTag = "$SETTINGS_REGULATORY_PREFIX_TAG_PREFIX${prefix.name}",
            ) { onToggle(prefix, it) }
        }
    }
}

/**
 * Shown under Strict offline while it's on: one database update over the
 * network, after which offline mode is still on (#62). The row says how it
 * went, since the Dashboard's sync status isn't on screen here.
 */
@Composable
internal fun UpdateListsOnceRow(viewModel: MainViewModel) {
    val syncState by viewModel.syncState.collectAsStateWithLifecycle()
    var requested by rememberSaveable { mutableStateOf(false) }
    val status =
        when {
            !requested -> stringResource(R.string.settings_update_lists_once_desc)
            syncState is SyncState.Syncing -> stringResource(R.string.settings_update_lists_once_running)
            syncState is SyncState.Success -> (syncState as SyncState.Success).message
            syncState is SyncState.Warning -> (syncState as SyncState.Warning).message
            syncState is SyncState.Error -> (syncState as SyncState.Error).message
            else -> stringResource(R.string.settings_update_lists_once_desc)
        }
    SettingsLinkRow(
        title = stringResource(R.string.settings_update_lists_once),
        value = status,
        icon = Icons.Default.CloudDownload,
        stackValue = true,
        modifier = Modifier.testTag(SETTINGS_UPDATE_LISTS_ONCE_TAG),
    ) {
        if (syncState !is SyncState.Syncing) {
            requested = true
            viewModel.updateListsOnce()
        }
    }
}

internal const val SETTINGS_UPDATE_LISTS_ONCE_TAG = "settings_update_lists_once"
