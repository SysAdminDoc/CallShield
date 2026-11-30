package com.sysadmindoc.callshield.ui.screens.main

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.PhoneCallback
import androidx.compose.material.icons.automirrored.filled.TextSnippet
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingFlat
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.PhoneDisabled
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.SpeakerNotesOff
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.BlockingProfiles
import com.sysadmindoc.callshield.data.ContactExchanges
import com.sysadmindoc.callshield.data.ExpectingCall
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.areacodes.AreaCodeLookup
import com.sysadmindoc.callshield.data.model.AppReleaseNotice
import com.sysadmindoc.callshield.permissions.BackgroundExecutionRisk
import com.sysadmindoc.callshield.permissions.BackgroundExecutionStatus
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.service.ProtectionHold
import com.sysadmindoc.callshield.ui.ContactsOnlyPausedNote
import com.sysadmindoc.callshield.ui.ExchangeBlock
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.SyncState
import com.sysadmindoc.callshield.ui.blockAreaCodeWithUndo
import com.sysadmindoc.callshield.ui.blockExchangeWithUndo
import com.sysadmindoc.callshield.ui.countsByAreaCode
import com.sysadmindoc.callshield.ui.exchangeBlock
import com.sysadmindoc.callshield.ui.exchangeKey
import com.sysadmindoc.callshield.ui.friendlyMatchReasonLabel
import com.sysadmindoc.callshield.ui.rememberAllowContacts
import com.sysadmindoc.callshield.ui.rememberHomeRegion
import com.sysadmindoc.callshield.ui.rememberPermissionRequest
import com.sysadmindoc.callshield.ui.rememberRoleRequest
import com.sysadmindoc.callshield.ui.rememberSettingsPinGuard
import com.sysadmindoc.callshield.ui.suggestedExchanges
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
import com.sysadmindoc.callshield.ui.theme.StatusPill
import com.sysadmindoc.callshield.ui.theme.hapticConfirm
import com.sysadmindoc.callshield.ui.theme.hapticTick
import com.sysadmindoc.callshield.util.relativeTimeSpan
import com.sysadmindoc.callshield.util.startActivitySafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.util.Date

@Composable
fun DashboardScreen(
    viewModel: MainViewModel,
    onOpenSettings: (() -> Unit)? = null,
) {
    val totalBlocked by viewModel.totalBlocked.collectAsStateWithLifecycle()
    val blockedToday by viewModel.blockedToday.collectAsStateWithLifecycle()
    val spamCount by viewModel.spamCount.collectAsStateWithLifecycle()
    val syncState by viewModel.syncState.collectAsStateWithLifecycle()
    val strictOffline by viewModel.strictOfflineEnabled.collectAsStateWithLifecycle()
    val blockCallsEnabled by viewModel.blockCallsEnabled.collectAsStateWithLifecycle()
    val blockSmsEnabled by viewModel.blockSmsEnabled.collectAsStateWithLifecycle()
    val protectionHold by viewModel.protectionHold.collectAsStateWithLifecycle()
    val blockHidden by viewModel.blockUnknownEnabled.collectAsStateWithLifecycle()
    val aggressiveMode by viewModel.aggressiveModeEnabled.collectAsStateWithLifecycle()
    val quietHours by viewModel.timeBlockEnabled.collectAsStateWithLifecycle()
    val contactsOnly by viewModel.contactsOnlyEnabled.collectAsStateWithLifecycle()
    val heuristics by viewModel.heuristicsEnabled.collectAsStateWithLifecycle()
    val smsContent by viewModel.smsContentEnabled.collectAsStateWithLifecycle()
    val stirShaken by viewModel.stirShakenEnabled.collectAsStateWithLifecycle()
    val neighborSpoof by viewModel.neighborSpoofEnabled.collectAsStateWithLifecycle()
    val mlScorer by viewModel.mlScorerEnabled.collectAsStateWithLifecycle()
    val rcsFilter by viewModel.rcsFilterEnabled.collectAsStateWithLifecycle()
    val expectingCallUntil by viewModel.expectingCallUntil.collectAsStateWithLifecycle()
    val appReleaseNotice by viewModel.appReleaseNotice.collectAsStateWithLifecycle()
    val pushAlert by viewModel.pushAlertEnabled.collectAsStateWithLifecycle()
    val meetingMode by viewModel.meetingModeEnabled.collectAsStateWithLifecycle()
    val freqEscalation by viewModel.freqEscalationEnabled.collectAsStateWithLifecycle()
    val blockedThisWeek by viewModel.blockedThisWeek.collectAsStateWithLifecycle()
    val blockedCallsThisWeek by viewModel.blockedCallsThisWeek.collectAsStateWithLifecycle()
    val blockedSmsThisWeek by viewModel.blockedSmsThisWeek.collectAsStateWithLifecycle()
    val blockedLastWeek by viewModel.blockedLastWeek.collectAsStateWithLifecycle()
    val blockedCalls by viewModel.recentBlockedCalls.collectAsStateWithLifecycle()
    val areaCodeAggregates by viewModel.logAreaCodeCounts.collectAsStateWithLifecycle()
    val scanResult by viewModel.scanResult.collectAsStateWithLifecycle()
    val smsScanResult by viewModel.smsScanResult.collectAsStateWithLifecycle()
    val lastSync by viewModel.lastSyncTimestamp.collectAsStateWithLifecycle()
    val lastSyncSource by viewModel.lastSyncSource.collectAsStateWithLifecycle()
    val activeProfile by viewModel.activeProfile.collectAsStateWithLifecycle()
    val currentProfileSettings =
        BlockingProfiles.Settings(
            blockCalls = blockCallsEnabled,
            analyzeSms = blockSmsEnabled,
            blockHidden = blockHidden,
            aggressive = aggressiveMode,
            quietHours = quietHours,
            contactsOnly = contactsOnly,
        )
    val displayedProfile =
        activeProfile?.takeIf { it.settings == currentProfileSettings }
            ?: BlockingProfiles.Profile.entries.firstOrNull { it.settings == currentProfileSettings }
    val context = LocalContext.current
    val profileScope = rememberCoroutineScope()
    val profileSnackbar = remember { SnackbarHostState() }
    val profileAppliedMessage = stringResource(R.string.profile_applied)
    val profileFailedMessage = stringResource(R.string.profile_failed)
    val profileUndoLabel = stringResource(R.string.profile_undo)
    var profileApplying by remember { mutableStateOf(false) }
    // Turning protection down from Home asks for the caregiver's Settings PIN when one is set.
    val pinGuard = rememberSettingsPinGuard(viewModel)

    fun applyProfileNow(profile: BlockingProfiles.Profile) {
        if (profileApplying) return
        profileApplying = true
        profileScope.launch {
            try {
                val applied = viewModel.applyProfileHeld(profile)
                val previous = applied.previous
                profileApplying = false
                profileSnackbar.currentSnackbarData?.dismiss()
                // A toast already says when the held part takes effect, and picking another profile drops it.
                if (applied.outcome is ProtectionHold.Outcome.Held) return@launch
                if (profileSnackbar.showSnackbar(profileAppliedMessage, actionLabel = profileUndoLabel, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                    profileApplying = true
                    viewModel.undoProfile(previous)
                    profileApplying = false
                }
            } catch (_: Exception) {
                profileApplying = false
                profileSnackbar.showSnackbar(profileFailedMessage)
            }
        }
    }

    // Undo only puts back what was there, so it never asks for the PIN.
    fun selectProfile(profile: BlockingProfiles.Profile) {
        if (profileApplying) return
        if (BlockingProfiles.weakens(currentProfileSettings, profile.settings)) {
            pinGuard { applyProfileNow(profile) }
        } else {
            applyProfileNow(profile)
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val numberFormatter = remember { NumberFormat.getIntegerInstance() }
    val openPermissions = onOpenSettings ?: { openAppSettings(context) }
    val scanningCalls by viewModel.scanningCalls.collectAsStateWithLifecycle()
    val scanningSms by viewModel.scanningSms.collectAsStateWithLifecycle()
    val roleManager =
        remember(context) {
            context.getSystemService(Context.ROLE_SERVICE) as? RoleManager
        }
    var permissionRefreshTick by remember { mutableIntStateOf(0) }
    val backgroundExecutionRisk =
        remember(context, permissionRefreshTick) {
            BackgroundExecutionStatus.evaluate(context)
        }
    var backgroundWarningDismissed by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(backgroundExecutionRisk) {
        if (backgroundExecutionRisk == BackgroundExecutionRisk.Ok) {
            backgroundWarningDismissed = false
        }
    }

    // An area code block takes effect at once; its snackbar offers Undo.
    val areaSnackbar = remember { SnackbarHostState() }
    val areaResources = LocalContext.current.resources

    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    permissionRefreshTick++
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val missingPerms =
        remember(
            context,
            permissionRefreshTick,
            blockCallsEnabled,
            blockSmsEnabled,
        ) {
            CallShieldPermissions.missingEnabledProtectionPermissions(
                context = context,
                callsEnabled = blockCallsEnabled,
                smsEnabled = blockSmsEnabled,
            )
        }
    val callPermissionsReady =
        remember(context, permissionRefreshTick) {
            CallShieldPermissions.hasCallProtectionPermissions(context)
        }
    val smsPermissionsReady =
        remember(context, permissionRefreshTick) {
            CallShieldPermissions.hasSmsProtectionPermissions(context)
        }
    val callLogReady =
        remember(context, permissionRefreshTick) {
            CallShieldPermissions.isPermissionGranted(context, Manifest.permission.READ_CALL_LOG)
        }
    val smsInboxReady =
        remember(context, permissionRefreshTick) {
            CallShieldPermissions.canReadSmsInbox(context)
        }
    val spamDatabaseReady = spamCount > 0
    val callScreenerReady =
        remember(roleManager, permissionRefreshTick) {
            CallShieldPermissions.hasCallScreeningRole(roleManager)
        }
    val overlayGranted =
        remember(context, permissionRefreshTick) {
            CallShieldPermissions.canDrawOverlays(context)
        }
    val notificationsGranted =
        remember(context, permissionRefreshTick) {
            CallShieldPermissions.hasNotificationPermission(context)
        }
    val notificationAccessGranted =
        remember(context, permissionRefreshTick) {
            CallShieldPermissions.hasNotificationListenerAccess(context)
        }
    val contactsGranted =
        remember(context, permissionRefreshTick) {
            CallShieldPermissions.isPermissionGranted(context, Manifest.permission.READ_CONTACTS)
        }
    val allowContacts = rememberAllowContacts { permissionRefreshTick++ }
    val corePermissionsReady = missingPerms.isEmpty()
    // The Enable buttons do what they name, as setup's do. They used to open
    // Settings, which lands on Basic, and Basic has no overlay control at all.
    // Review permissions still opens Settings, where each missing item has a
    // Grant or Enable button.
    // These point to App info, or Default apps for the role, with a hint once
    // Android has stopped showing its dialog, since the request then comes
    // back at once with nothing on screen.
    val screeningRoleRequest =
        rememberRoleRequest(R.string.role_call_screening_in_default_apps, roleHeld = { CallShieldPermissions.hasCallScreeningRole(roleManager) }) {
            permissionRefreshTick++
        }
    val notificationPermissionRequest =
        rememberPermissionRequest(R.string.permission_notifications_in_app_info) { permissionRefreshTick++ }
    val callLogPermissionRequest =
        rememberPermissionRequest(R.string.permission_call_log_in_app_info) { permissionRefreshTick++ }
    val smsPermissionRequest =
        rememberPermissionRequest(R.string.permission_sms_in_app_info) { permissionRefreshTick++ }
    val enableCallScreening: () -> Unit = {
        val intent = roleManager?.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
        try {
            if (intent != null) screeningRoleRequest(intent) else openPermissions()
        } catch (_: Exception) {
            openPermissions()
        }
    }
    val enableOverlay: () -> Unit = {
        context.startActivitySafely(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
            onFailure = { openAppSettings(context) },
        )
    }
    val enableNotificationAccess: () -> Unit = {
        context.startActivitySafely(
            CallShieldPermissions.notificationAccessIntent(context),
            onFailure = { context.startActivitySafely(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
        )
    }
    val enableNotifications: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionRequest(listOf(Manifest.permission.POST_NOTIFICATIONS))
        } else {
            context.startActivitySafely(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                onFailure = { openAppSettings(context) },
            )
        }
    }
    val dashboardStatus =
        remember(
            blockCallsEnabled,
            blockSmsEnabled,
            callPermissionsReady,
            smsPermissionsReady,
            corePermissionsReady,
            spamDatabaseReady,
            callScreenerReady,
            overlayGranted,
            notificationsGranted,
        ) {
            buildDashboardStatusModel(
                blockCallsEnabled = blockCallsEnabled,
                blockSmsEnabled = blockSmsEnabled,
                callPermissionsReady = callPermissionsReady,
                smsPermissionsReady = smsPermissionsReady,
                permissionsReady = corePermissionsReady,
                spamDatabaseReady = spamDatabaseReady,
                callScreenerReady = callScreenerReady,
                overlayGranted = overlayGranted,
                notificationsGranted = notificationsGranted,
            )
        }
    val protectionEnabled = dashboardStatus.protectionEnabled
    val callProtectionReady = dashboardStatus.callProtectionReady
    val smsProtectionReady = dashboardStatus.smsProtectionReady
    val shieldActive = dashboardStatus.shieldActive
    val requiredSetupComplete = dashboardStatus.requiredSetupComplete
    val requiredSetupTotal = dashboardStatus.requiredSetupTotal
    val heroTitle =
        when (dashboardStatus.heroMode) {
            DashboardHeroMode.Active -> stringResource(R.string.dashboard_protection_active)
            DashboardHeroMode.SetupNeeded -> stringResource(R.string.dashboard_setup_needed)
            DashboardHeroMode.Disabled -> stringResource(R.string.dashboard_protection_disabled)
        }
    val heroSubtitle =
        when {
            dashboardStatus.heroMode == DashboardHeroMode.SetupNeeded && requiredSetupComplete < requiredSetupTotal -> {
                stringResource(
                    R.string.dashboard_setup_progress,
                    numberFormatter.format(requiredSetupComplete),
                    numberFormatter.format(requiredSetupTotal),
                )
            }

            shieldActive && blockCallsEnabled && blockSmsEnabled -> {
                stringResource(R.string.dashboard_calls_and_texts_protected)
            }

            shieldActive && blockCallsEnabled -> {
                stringResource(R.string.dashboard_calls_protected)
            }

            shieldActive && blockSmsEnabled -> {
                stringResource(R.string.dashboard_texts_protected)
            }

            !protectionEnabled -> {
                stringResource(R.string.dashboard_turn_on_protection_hint)
            }

            !corePermissionsReady -> {
                stringResource(R.string.dashboard_finish_permissions_hint)
            }

            !spamDatabaseReady -> {
                stringResource(R.string.dashboard_finish_setup_hint)
            }

            blockCallsEnabled && !callScreenerReady -> {
                stringResource(R.string.dashboard_call_screener_missing_hint)
            }

            else -> {
                stringResource(R.string.dashboard_finish_setup_hint)
            }
        }
    val heroAction =
        when {
            !corePermissionsReady -> {
                HeroAction(
                    label = stringResource(R.string.dashboard_review_permissions),
                    icon = Icons.Default.Settings,
                    onClick = openPermissions,
                )
            }

            !spamDatabaseReady -> {
                HeroAction(
                    label = stringResource(R.string.dashboard_sync_database),
                    icon = Icons.Default.Sync,
                    onClick = {
                        hapticTick(context)
                        viewModel.sync()
                    },
                )
            }

            blockCallsEnabled && !callScreenerReady -> {
                HeroAction(
                    label = stringResource(R.string.dashboard_enable_call_screening),
                    icon = Icons.AutoMirrored.Filled.PhoneCallback,
                    onClick = enableCallScreening,
                )
            }

            else -> {
                null
            }
        }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        var heroVisible by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { heroVisible = true }
        val heroAlpha by animateFloatAsState(
            targetValue = if (heroVisible) 1f else 0f,
            animationSpec = tween(600, easing = FastOutSlowInEasing),
            label = "heroAlpha",
        )
        val heroScale by animateFloatAsState(
            targetValue = if (heroVisible) 1f else 0.96f,
            animationSpec = tween(600, easing = FastOutSlowInEasing),
            label = "heroScale",
        )
        DashboardHeroCard(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        alpha = heroAlpha
                        scaleX = heroScale
                        scaleY = heroScale
                    },
            dashboardStatus = dashboardStatus,
            heroTitle = heroTitle,
            heroSubtitle = heroSubtitle,
            requiredSetupComplete = requiredSetupComplete,
            requiredSetupTotal = requiredSetupTotal,
            blockedCallsThisWeek = blockedCallsThisWeek,
            blockedSmsThisWeek = blockedSmsThisWeek,
            engineCount =
                runnableEngineCount(
                    toggles =
                        EngineToggles(
                            stirShaken = stirShaken,
                            heuristics = heuristics,
                            smsContent = smsContent,
                            neighborSpoof = neighborSpoof,
                            mlScorer = mlScorer,
                            rcsFilter = rcsFilter,
                            freqEscalation = freqEscalation,
                        ),
                    paths =
                        protectionPaths(
                            blockCallsEnabled = blockCallsEnabled,
                            callScreenerReady = callScreenerReady,
                            blockSmsEnabled = blockSmsEnabled,
                            smsPermissionsReady = smsPermissionsReady,
                            rcsFilter = rcsFilter,
                            notificationAccessGranted = notificationAccessGranted,
                        ),
                    spamDatabaseReady = spamDatabaseReady,
                ),
            databaseCount = spamCount,
            lastSync = lastSync,
            lastSyncSource = lastSyncSource,
            syncState = syncState,
            strictOffline = strictOffline,
            heroAction = heroAction,
            onSyncDatabase = {
                hapticTick(context)
                viewModel.sync()
            },
        )

        DashboardStatsRow(
            totalBlocked = totalBlocked,
            blockedToday = blockedToday,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val callsActive = blockCallsEnabled && callProtectionReady
            val textsActive = blockSmsEnabled && smsProtectionReady
            PremiumCard(
                modifier = Modifier.weight(1f),
                onClick = openPermissions,
                accentColor = if (callsActive) CatGreen else CatYellow,
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    PremiumIconTile(Icons.Default.Phone, if (callsActive) CatGreen else CatYellow, showContainer = true)
                    Text(stringResource(R.string.onboarding_call_screening_title), style = MaterialTheme.typography.titleSmall)
                    Text(
                        stringResource(
                            when {
                                callsActive -> R.string.dashboard_status_ready
                                blockCallsEnabled -> R.string.dashboard_status_needed
                                else -> R.string.dashboard_profile_off
                            },
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (callsActive) CatGreen else CatYellow,
                    )
                }
            }
            PremiumCard(
                modifier = Modifier.weight(1f),
                onClick = openPermissions,
                accentColor = if (textsActive) CatGreen else CatYellow,
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    PremiumIconTile(Icons.Default.Sms, if (textsActive) CatGreen else CatYellow, showContainer = true)
                    Text(stringResource(R.string.dashboard_block_sms), style = MaterialTheme.typography.titleSmall)
                    Text(
                        stringResource(
                            when {
                                textsActive -> R.string.dashboard_status_ready
                                blockSmsEnabled -> R.string.dashboard_status_needed
                                else -> R.string.dashboard_profile_off
                            },
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (textsActive) CatGreen else CatYellow,
                    )
                }
            }
        }

        if (blockedThisWeek > 0 || blockedLastWeek > 0) {
            val diff = blockedThisWeek - blockedLastWeek
            val trendIcon =
                when {
                    diff > 0 -> Icons.AutoMirrored.Filled.TrendingUp
                    diff < 0 -> Icons.AutoMirrored.Filled.TrendingDown
                    else -> Icons.AutoMirrored.Filled.TrendingFlat
                }
            val trendColor =
                when {
                    diff > 0 -> CatRed
                    diff < 0 -> CatGreen
                    else -> CatSubtext
                }
            val trendText =
                when {
                    diff > 0 -> stringResource(R.string.dashboard_trend_more, numberFormatter.format(diff))
                    diff < 0 -> stringResource(R.string.dashboard_trend_fewer, numberFormatter.format(-diff))
                    else -> stringResource(R.string.dashboard_trend_same)
                }
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(trendIcon, null, tint = trendColor, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(trendText, style = MaterialTheme.typography.labelSmall, color = trendColor)
            }
        }

        val lastBlocked = blockedCalls.firstOrNull { it.wasBlocked }
        if (lastBlocked != null) {
            PremiumCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 12.dp,
                onClick = { viewModel.openNumberDetail(lastBlocked.number) },
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (lastBlocked.isCall) Icons.Default.PhoneDisabled else Icons.Default.SpeakerNotesOff,
                        null,
                        tint = if (lastBlocked.isCall) CatRed else CatMauve,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(
                                R.string.dashboard_last_blocked,
                                PhoneFormatter.formatIsolated(lastBlocked.number),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "${relativeTimeText(lastBlocked.timestamp)} · ${friendlyMatchReasonLabel(lastBlocked.reasonCode.wireValue)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = CatOverlay,
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = CatOverlay, modifier = Modifier.size(16.dp))
                }
            }
        } else {
            PremiumCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PremiumIconTile(Icons.Default.Shield, CatGreen, showContainer = true)
                    Column {
                        Text(
                            stringResource(R.string.dashboard_no_recent_blocked_calls),
                            style = MaterialTheme.typography.titleSmall,
                            color = CatText,
                        )
                        Text(
                            stringResource(R.string.dashboard_no_recent_blocked_calls_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = CatSubtext,
                        )
                    }
                }
            }
        }

        PremiumCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp)) {
                SectionHeader(stringResource(R.string.dashboard_quick_profiles), CatGreen)
                SnackbarHost(profileSnackbar)
                Spacer(Modifier.height(12.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProfileChip(
                        Modifier.weight(1f),
                        stringResource(BlockingProfiles.Profile.WORK.labelRes),
                        CatGreen,
                        displayedProfile == BlockingProfiles.Profile.WORK,
                    ) { selectProfile(BlockingProfiles.Profile.WORK) }
                    ProfileChip(
                        Modifier.weight(1f),
                        stringResource(BlockingProfiles.Profile.MAX.labelRes),
                        CatRed,
                        displayedProfile == BlockingProfiles.Profile.MAX,
                    ) { selectProfile(BlockingProfiles.Profile.MAX) }
                    ProfileChip(
                        Modifier.weight(1f),
                        stringResource(BlockingProfiles.Profile.CONTACTS_ONLY.labelRes),
                        CatBlue,
                        displayedProfile == BlockingProfiles.Profile.CONTACTS_ONLY,
                    ) { selectProfile(BlockingProfiles.Profile.CONTACTS_ONLY) }
                }
                Spacer(Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProfileChip(
                        Modifier.weight(1f),
                        stringResource(BlockingProfiles.Profile.PERSONAL.labelRes),
                        CatGreen,
                        displayedProfile == BlockingProfiles.Profile.PERSONAL,
                    ) { selectProfile(BlockingProfiles.Profile.PERSONAL) }
                    ProfileChip(
                        Modifier.weight(1f),
                        stringResource(BlockingProfiles.Profile.SLEEP.labelRes),
                        CatMauve,
                        displayedProfile == BlockingProfiles.Profile.SLEEP,
                    ) { selectProfile(BlockingProfiles.Profile.SLEEP) }
                    ProfileChip(
                        Modifier.weight(1f),
                        stringResource(BlockingProfiles.Profile.OFF.labelRes),
                        CatOverlay,
                        displayedProfile == BlockingProfiles.Profile.OFF,
                    ) { selectProfile(BlockingProfiles.Profile.OFF) }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text =
                        displayedProfile?.let { stringResource(it.descriptionRes) }
                            ?: stringResource(R.string.profile_custom_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = CatSubtext,
                )
                if (contactsOnly && !contactsGranted) {
                    Spacer(Modifier.height(12.dp))
                    ContactsOnlyPausedNote(onAllow = allowContacts)
                }
            }
        }

        DashboardSetupChecklistCard(
            dashboardStatus = dashboardStatus,
            corePermissionsReady = corePermissionsReady,
            syncState = syncState,
            spamDatabaseReady = spamDatabaseReady,
            spamCount = spamCount,
            blockCallsEnabled = blockCallsEnabled,
            callScreenerReady = callScreenerReady,
            overlayGranted = overlayGranted,
            notificationsGranted = notificationsGranted,
            notificationAccessNeeded =
                notificationAccessNeeded(
                    rcsFilter = rcsFilter,
                    blockSmsEnabled = blockSmsEnabled,
                    pushAlert = pushAlert,
                    meetingMode = meetingMode,
                    notificationAccessGranted = notificationAccessGranted,
                ),
            onReviewPermissions = openPermissions,
            onSyncDatabase = {
                hapticTick(context)
                viewModel.sync()
            },
            onEnableCallScreener = enableCallScreening,
            onEnableOverlay = enableOverlay,
            onEnableNotifications = enableNotifications,
            onEnableNotificationAccess = enableNotificationAccess,
        )

        if (backgroundExecutionRisk != BackgroundExecutionRisk.Ok && !backgroundWarningDismissed) {
            BackgroundExecutionWarning(
                risk = backgroundExecutionRisk,
                showMiuiAction = remember { BackgroundExecutionStatus.isLikelyMiui() },
                onOpenBatterySettings = {
                    context.startActivitySafely(
                        BackgroundExecutionStatus.batteryExemptionSettingsIntent(context),
                    )
                },
                onOpenMiuiSettings = {
                    context.startActivitySafely(BackgroundExecutionStatus.miuiAutostartIntent())
                },
                onDismiss = { backgroundWarningDismissed = true },
            )
        }

        appReleaseNotice?.let { notice ->
            AppReleaseNoticeCard(
                notice = notice,
                onOpen = { context.startActivitySafely(Intent(Intent.ACTION_VIEW, Uri.parse(notice.releaseUrl))) },
                onDismiss = { viewModel.dismissAppReleaseNotice(notice.versionCode) },
            )
        }

        PremiumCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp)) {
                SectionHeader(stringResource(R.string.dashboard_quick_controls), CatGreen)
                Spacer(Modifier.height(12.dp))
                val callsHeld = ProtectionHold.Switch.BLOCK_CALLS in protectionHold.switchesOff
                val smsHeld = ProtectionHold.Switch.BLOCK_SMS in protectionHold.switchesOff
                val holdNote = ProtectionHold.pendingNote(context, protectionHold.releaseAt)
                // A change waiting for a call to be over shows as made; turning it back on drops it.
                QuickToggle(
                    icon = Icons.Default.Phone,
                    label = stringResource(R.string.dashboard_block_calls),
                    checked = blockCallsEnabled && !callsHeld,
                    note = holdNote.takeIf { callsHeld },
                ) { on -> if (on) viewModel.setBlockCalls(true) else pinGuard { viewModel.setBlockCalls(false) } }
                GradientDivider(modifier = Modifier.padding(vertical = 4.dp))
                QuickToggle(
                    icon = Icons.Default.Sms,
                    label = stringResource(R.string.dashboard_block_sms),
                    checked = blockSmsEnabled && !smsHeld,
                    note = holdNote.takeIf { smsHeld },
                ) { on -> if (on) viewModel.setBlockSms(true) else pinGuard { viewModel.setBlockSms(false) } }
            }
        }

        PremiumCard(modifier = Modifier.fillMaxWidth(), accentColor = CatGreen) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SectionHeader(stringResource(R.string.dashboard_quick_actions), CatGreen)
                DashboardActionRow(
                    icon = Icons.Default.Sync,
                    title = stringResource(R.string.dashboard_sync_database),
                    subtitle =
                        if (spamDatabaseReady) {
                            pluralStringResource(
                                R.plurals.dashboard_action_sync_subtitle_ready,
                                spamCount,
                                numberFormatter.format(spamCount),
                            )
                        } else {
                            stringResource(R.string.dashboard_action_sync_subtitle)
                        },
                    accentColor = CatGreen,
                    actionLabel = stringResource(R.string.dashboard_sync),
                    loading = syncState is SyncState.Syncing,
                    enabled = syncState !is SyncState.Syncing,
                ) {
                    hapticTick(context)
                    viewModel.sync()
                }
                GradientDivider()
                ExpectingCallRow(
                    until = expectingCallUntil,
                    // A window lets unknown callers ring, so it asks for the PIN; ending one never does.
                    onStart = { length -> pinGuard { viewModel.startExpectingCall(length) } },
                    onEnd = viewModel::endExpectingCall,
                )
                GradientDivider()
                DashboardActionRow(
                    icon = Icons.Default.Call,
                    title = stringResource(R.string.dashboard_scan_calls),
                    subtitle =
                        if (callLogReady) {
                            stringResource(R.string.dashboard_action_scan_calls_subtitle)
                        } else {
                            stringResource(R.string.dashboard_action_calls_permissions_subtitle)
                        },
                    accentColor = CatBlue,
                    // Asks for the one permission the scan needs, right here.
                    // Settings only lists it while call blocking is on.
                    actionLabel =
                        if (callLogReady) {
                            stringResource(R.string.dashboard_action_run)
                        } else {
                            stringResource(R.string.settings_access_grant)
                        },
                    loading = scanningCalls,
                    enabled = !scanningCalls,
                ) {
                    if (callLogReady) {
                        hapticTick(context)
                        viewModel.scanCallLog()
                    } else {
                        callLogPermissionRequest(listOf(Manifest.permission.READ_CALL_LOG))
                    }
                }
                GradientDivider()
                DashboardActionRow(
                    icon = Icons.AutoMirrored.Filled.TextSnippet,
                    title = stringResource(R.string.dashboard_scan_sms_inbox),
                    subtitle =
                        if (smsInboxReady) {
                            stringResource(R.string.dashboard_action_scan_sms_subtitle)
                        } else {
                            stringResource(R.string.dashboard_action_sms_permissions_subtitle)
                        },
                    accentColor = CatMauve,
                    actionLabel =
                        if (smsInboxReady) {
                            stringResource(R.string.dashboard_action_run)
                        } else {
                            stringResource(R.string.settings_access_grant)
                        },
                    loading = scanningSms,
                    enabled = !scanningSms,
                ) {
                    if (smsInboxReady) {
                        hapticTick(context)
                        viewModel.scanSmsInbox()
                    } else {
                        smsPermissionRequest(listOf(Manifest.permission.READ_SMS))
                    }
                }
            }
        }

        AnimatedVisibility(
            syncState is SyncState.Success ||
                syncState is SyncState.Warning ||
                syncState is SyncState.Error,
        ) {
            val accentColor =
                when (syncState) {
                    is SyncState.Success -> CatGreen
                    is SyncState.Warning -> CatYellow
                    else -> CatRed
                }
            val message =
                when (syncState) {
                    is SyncState.Success -> (syncState as SyncState.Success).message
                    is SyncState.Warning -> (syncState as SyncState.Warning).message
                    is SyncState.Error -> (syncState as SyncState.Error).message
                    else -> ""
                }
            PremiumCard(
                modifier = Modifier.fillMaxWidth(),
                accentColor = accentColor,
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (syncState is SyncState.Success) Icons.Default.CheckCircle else Icons.Default.Warning,
                        null,
                        tint = accentColor,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        message,
                        color = accentColor,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        scanResult?.let { result ->
            PremiumCard(
                modifier = Modifier.fillMaxWidth(),
                accentColor =
                    if (result.error != null) {
                        CatRed
                    } else if (result.spamFound > 0) {
                        CatRed
                    } else {
                        CatGreen
                    },
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    SectionHeader(stringResource(R.string.dashboard_call_log_scan), CatBlue)
                    Spacer(Modifier.height(10.dp))
                    if (result.error != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Warning, null, tint = CatRed, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(result.error, color = CatRed, style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        val totalScannedText =
                            pluralStringResource(
                                R.plurals.dashboard_scan_unique_numbers_scanned,
                                result.totalScanned,
                                numberFormatter.format(result.totalScanned),
                            )
                        val spamFoundText =
                            pluralStringResource(
                                R.plurals.dashboard_scan_spam_found,
                                result.spamFound,
                                numberFormatter.format(result.spamFound),
                            )
                        Text(
                            stringResource(
                                R.string.dashboard_scan_result,
                                totalScannedText,
                                spamFoundText,
                            ),
                            color = if (result.spamFound > 0) CatRed else CatGreen,
                        )
                        for (spam in result.spamNumbers.take(5)) {
                            Spacer(Modifier.height(6.dp))
                            GradientDivider()
                            Spacer(Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        PhoneFormatter.formatIsolated(spam.number),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        "${numberFormatter.format(spam.callCount)}x | ${friendlyMatchReasonLabel(spam.matchReason)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = CatSubtext,
                                    )
                                }
                                PremiumCompactButton(
                                    label = stringResource(R.string.dashboard_block),
                                    icon = Icons.Default.Block,
                                    color = CatRed,
                                    onClick = { viewModel.blockNumber(spam.number, spam.type) },
                                )
                            }
                        }
                        if (result.spamNumbers.size > 5) {
                            Spacer(Modifier.height(4.dp))
                            val moreCount = result.spamNumbers.size - 5
                            Text(
                                pluralStringResource(
                                    R.plurals.dashboard_scan_more,
                                    moreCount,
                                    numberFormatter.format(moreCount),
                                ),
                                color = CatOverlay,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    } // else (no error)
                }
            }
        }

        smsScanResult?.let { result ->
            PremiumCard(
                modifier = Modifier.fillMaxWidth(),
                accentColor =
                    if (result.error != null) {
                        CatRed
                    } else if (result.spamFound > 0) {
                        CatRed
                    } else {
                        CatGreen
                    },
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    SectionHeader(stringResource(R.string.dashboard_sms_inbox_scan), CatMauve)
                    Spacer(Modifier.height(10.dp))
                    if (result.error != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Warning, null, tint = CatRed, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(result.error, color = CatRed, style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        val totalScannedText =
                            pluralStringResource(
                                R.plurals.dashboard_sms_scan_messages_scanned,
                                result.totalScanned,
                                numberFormatter.format(result.totalScanned),
                            )
                        val spamFoundText =
                            pluralStringResource(
                                R.plurals.dashboard_scan_spam_found,
                                result.spamFound,
                                numberFormatter.format(result.spamFound),
                            )
                        Text(
                            stringResource(
                                R.string.dashboard_sms_scan_result,
                                totalScannedText,
                                spamFoundText,
                            ),
                            color = if (result.spamFound > 0) CatRed else CatGreen,
                        )
                        for (sms in result.spamMessages.take(5)) {
                            Spacer(Modifier.height(6.dp))
                            GradientDivider()
                            Spacer(Modifier.height(6.dp))
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        PhoneFormatter.formatIsolated(sms.number),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(sms.body, style = MaterialTheme.typography.bodySmall, color = CatSubtext, maxLines = 1)
                                    Text(friendlyMatchReasonLabel(sms.matchReason), style = MaterialTheme.typography.labelSmall, color = CatPeach)
                                }
                                PremiumCompactButton(
                                    label = stringResource(R.string.dashboard_block),
                                    icon = Icons.Default.Block,
                                    color = CatRed,
                                    onClick = { viewModel.blockNumber(sms.number, sms.type) },
                                )
                            }
                        }
                        if (result.spamMessages.size > 5) {
                            Spacer(Modifier.height(4.dp))
                            val moreCount = result.spamMessages.size - 5
                            Text(
                                pluralStringResource(
                                    R.plurals.dashboard_scan_more,
                                    moreCount,
                                    numberFormatter.format(moreCount),
                                ),
                                color = CatOverlay,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    } // else (no error)
                }
            }
        }

        val homeRegion = rememberHomeRegion()
        val topAreaCodes =
            remember(areaCodeAggregates, homeRegion) {
                countsByAreaCode(areaCodeAggregates, homeRegion)
                    .filter { it.second >= 5 }
                    .take(3)
            }
        val exchangeSightings by viewModel.recentNanpSightings.collectAsStateWithLifecycle()
        val myReports by viewModel.communityReports.collectAsStateWithLifecycle()
        val wildcardRules by viewModel.wildcardRules.collectAsStateWithLifecycle()
        val slowExchanges by produceState(emptyList<Pair<ExchangeBlock, Int>>(), exchangeSightings, myReports, wildcardRules, homeRegion) {
            val blocked = wildcardRules.filter { it.enabled && !it.isRegex }.mapTo(HashSet()) { it.pattern }
            value =
                withContext(Dispatchers.IO) {
                    suggestedExchanges(
                        exchangeSightings,
                        myReports,
                        System.currentTimeMillis(),
                        homeRegion,
                        // Null without READ_SMS, or on a SIM that doesn't carry its number.
                        SpamHeuristics.shared.getUserPhoneNumber(context),
                        blocked,
                    ) {
                        ContactExchanges.read(context) { number -> exchangeBlock(number, homeRegion)?.let(::exchangeKey) }
                    }.take(3)
                }
        }
        if (topAreaCodes.isNotEmpty() || slowExchanges.isNotEmpty()) {
            PremiumCard(
                modifier = Modifier.fillMaxWidth(),
                accentColor = CatYellow,
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Lightbulb, null, tint = CatYellow, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.dashboard_smart_suggestions),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    slowExchanges.forEachIndexed { index, (block, count) ->
                        if (index > 0) {
                            GradientDivider(modifier = Modifier.padding(vertical = 2.dp))
                        }
                        val loc = AreaCodeLookup.lookup("+1${block.areaCode}", homeRegionIso = null) ?: block.areaCode
                        val exchangeRuleDescription = stringResource(R.string.dashboard_block_exchange_description, block.display, loc)
                        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                pluralStringResource(R.plurals.dashboard_spam_from_exchange, count, numberFormatter.format(count), block.display, loc),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            PremiumCompactButton(
                                label = stringResource(R.string.dashboard_block_area, "${block.areaCode}-${block.exchange}"),
                                icon = Icons.Default.FilterAlt,
                                color = CatYellow,
                                onClick = {
                                    profileScope.launch {
                                        blockExchangeWithUndo(viewModel, areaSnackbar, areaResources, block, exchangeRuleDescription)
                                    }
                                },
                            )
                        }
                    }
                    topAreaCodes.forEachIndexed { index, (block, count) ->
                        if (index > 0 || slowExchanges.isNotEmpty()) {
                            GradientDivider(modifier = Modifier.padding(vertical = 2.dp))
                        }
                        val ac = block.areaCode
                        val loc = AreaCodeLookup.lookup("+1$ac", homeRegionIso = null) ?: ac
                        val areaRuleDescription = stringResource(R.string.dashboard_block_area_description, ac, loc)
                        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.dashboard_spam_from_area, numberFormatter.format(count), ac, loc),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            PremiumCompactButton(
                                label = stringResource(R.string.dashboard_block_area, ac),
                                icon = Icons.Default.FilterAlt,
                                color = CatYellow,
                                onClick = {
                                    profileScope.launch {
                                        blockAreaCodeWithUndo(viewModel, areaSnackbar, areaResources, block, areaRuleDescription)
                                    }
                                },
                            )
                        }
                    }
                    SnackbarHost(areaSnackbar)
                }
            }
        }
    }
}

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
    syncState: SyncState,
    heroAction: HeroAction?,
    strictOffline: Boolean = false,
    databaseCount: Int = 0,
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
        heroAction?.takeIf { it.icon != Icons.Default.Sync }?.let { action ->
            PremiumActionButton(
                label = action.label,
                icon = action.icon,
                color = CatGreen,
                onClick = action.onClick,
                enabled = syncState !is SyncState.Syncing || action.icon != Icons.Default.Sync,
                loading = syncState is SyncState.Syncing && action.icon == Icons.Default.Sync,
                modifier = Modifier.fillMaxWidth().height(50.dp),
            )
        }
        if (LocalDensity.current.fontScale >= 1.5f) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Sync, contentDescription = null, tint = heroColor, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(syncLabel, style = MaterialTheme.typography.bodyMedium, color = CatSubtext)
                }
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
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Default.Sync, contentDescription = null, tint = heroColor, modifier = Modifier.size(20.dp))
                Text(
                    syncLabel,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    color = CatSubtext,
                )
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
        GradientDivider()
        DashboardOutcomeSummary(
            blockedCalls = blockedCallsThisWeek,
            blockedTexts = blockedSmsThisWeek,
        )
        GradientDivider()
        val databaseValue =
            if (databaseCount > 0) {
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
    spamCount: Int,
    blockCallsEnabled: Boolean,
    callScreenerReady: Boolean,
    overlayGranted: Boolean,
    notificationsGranted: Boolean,
    notificationAccessNeeded: Boolean,
    onReviewPermissions: () -> Unit,
    onSyncDatabase: () -> Unit,
    onEnableCallScreener: (() -> Unit)?,
    onEnableOverlay: () -> Unit,
    onEnableNotifications: () -> Unit,
    onEnableNotificationAccess: () -> Unit,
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
                        pluralStringResource(
                            R.plurals.dashboard_database_ready_detail,
                            spamCount,
                            numberFormatter.format(spamCount),
                        )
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
                    detail = stringResource(R.string.dashboard_notification_access_needed_short),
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
private fun ExpectingCallRow(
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

private fun ExpectingCall.Length.labelRes(): Int =
    when (this) {
        ExpectingCall.Length.ONE_HOUR -> R.string.expecting_call_one_hour
        ExpectingCall.Length.THREE_HOURS -> R.string.expecting_call_three_hours
        ExpectingCall.Length.UNTIL_MIDNIGHT -> R.string.expecting_call_until_midnight
    }

@Composable
private fun DashboardActionRow(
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
private fun syncFreshnessColor(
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

private fun openAppSettings(context: Context) {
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
                .height(48.dp)
                .border(1.dp, if (isActive) color else CatMuted, RoundedCornerShape(ShapeSm))
                .semantics { selected = isActive },
        shape = RoundedCornerShape(ShapeSm),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
        colors =
            ButtonDefaults.textButtonColors(
                contentColor = color,
                containerColor = if (isActive) color.copy(alpha = 0.12f) else Color.Transparent,
            ),
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold, maxLines = 1)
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
        Text(title, style = MaterialTheme.typography.bodySmall, color = CatSubtext, maxLines = 1)
    }
}
