package com.sysadmindoc.callshield.ui.screens.onboarding

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.PhoneCallback
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.BlockingProfiles
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.permissions.InstallSource
import com.sysadmindoc.callshield.permissions.InstallSourceKind
import com.sysadmindoc.callshield.service.FeedTrustNotice
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.PermissionHints
import com.sysadmindoc.callshield.ui.PermissionHintsHost
import com.sysadmindoc.callshield.ui.rememberPermissionHints
import com.sysadmindoc.callshield.ui.rememberPermissionRequest
import com.sysadmindoc.callshield.ui.rememberPredictiveBack
import com.sysadmindoc.callshield.ui.rememberRoleRequest
import com.sysadmindoc.callshield.ui.screens.settings.SettingsToggle
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatMauve
import com.sysadmindoc.callshield.ui.theme.CatOverlay
import com.sysadmindoc.callshield.ui.theme.CatPeach
import com.sysadmindoc.callshield.ui.theme.CatRed
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatTeal
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.ui.theme.CatYellow
import com.sysadmindoc.callshield.ui.theme.GradientDivider
import com.sysadmindoc.callshield.ui.theme.LedgerCard
import com.sysadmindoc.callshield.ui.theme.PremiumActionButton
import com.sysadmindoc.callshield.ui.theme.SectionHeader
import com.sysadmindoc.callshield.ui.theme.ShapeMd
import com.sysadmindoc.callshield.ui.theme.ShapeXl
import com.sysadmindoc.callshield.util.startActivitySafely
import kotlinx.coroutines.launch

internal const val ONBOARDING_PRIMARY_ACTION_TAG = "onboarding_primary_action"
internal const val ONBOARDING_FINISH_BUTTON_TAG = "onboarding_finish_button"
internal const val ONBOARDING_CORE_PERMISSIONS_BUTTON_TAG = "onboarding_core_permissions_button"
internal const val ONBOARDING_NOTIFICATIONS_BUTTON_TAG = "onboarding_notifications_button"
internal const val ONBOARDING_OVERLAY_BUTTON_TAG = "onboarding_overlay_button"
internal const val ONBOARDING_SCREENER_BUTTON_TAG = "onboarding_screener_button"
internal const val ONBOARDING_NOTIFICATION_ACCESS_BUTTON_TAG = "onboarding_notification_access_button"
internal const val ONBOARDING_SKIP_OPTIONAL_BUTTON_TAG = "onboarding_skip_optional_button"
internal const val ONBOARDING_CALLS_ONLY_BUTTON_TAG = "onboarding_calls_only_button"
internal const val ONBOARDING_PROFILE_RECOMMENDED_TAG = "onboarding_profile_recommended"
internal const val ONBOARDING_PROFILE_STRICT_TAG = "onboarding_profile_strict"
internal const val ONBOARDING_PROFILE_CONTACTS_ONLY_TAG = "onboarding_profile_contacts_only"
internal const val ONBOARDING_STAY_OFFLINE_TAG = "onboarding_stay_offline"

@Composable
fun OnboardingScreen(
    viewModel: MainViewModel,
    /** Called with the Stay offline choice, which has to be saved before the first sync, and whether setup went on without SMS. */
    onComplete: (stayOffline: Boolean, callsOnly: Boolean) -> Unit,
    // True when "Run setup again" opened this over a finished setup: Back returns
    // to the app, and Finish without a new level keeps the current settings.
    reviewing: Boolean = false,
    onLeaveReview: () -> Unit = {},
) {
    BackHandler(enabled = reviewing, onBack = onLeaveReview)
    val context = LocalContext.current
    val roleManager = remember { context.getSystemService(Context.ROLE_SERVICE) as? RoleManager }
    val screenerSupported = remember(roleManager) { CallShieldPermissions.isCallScreeningRoleAvailable(roleManager) }
    var runtimePermissionsGranted by remember(context) {
        // Setup asks for the Phone permission too, but only the core grants gate
        // this step: Phone is Recommended, and denying it used to strand setup.
        mutableStateOf(CallShieldPermissions.hasCorePermissions(context))
    }
    var callPermissionsGranted by remember(context) {
        mutableStateOf(CallShieldPermissions.hasCallProtectionPermissions(context))
    }
    var callsOnly by rememberSaveable { mutableStateOf(false) }
    var notificationsGranted by remember(context) {
        mutableStateOf(CallShieldPermissions.hasNotificationPermission(context))
    }
    var overlayGranted by remember(context) { mutableStateOf(CallShieldPermissions.canDrawOverlays(context)) }
    var notificationAccessGranted by remember(context) {
        mutableStateOf(CallShieldPermissions.hasNotificationListenerAccess(context))
    }
    var screenerGranted by remember(roleManager) {
        mutableStateOf(CallShieldPermissions.hasCallScreeningRole(roleManager))
    }
    var runtimePermissionsBlocked by rememberSaveable { mutableStateOf(false) }
    val installSource = remember(context) { InstallSource.evaluate(context) }
    val installerLabel = remember(context) { InstallSource.installerLabel(context) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val permissionHints = rememberPermissionHints()
    val snackbarHostState = permissionHints.snackbars
    val scope = rememberCoroutineScope()
    // Follows the stored switch (off on a new install) until the person picks.
    val strictOffline by viewModel.strictOfflineEnabled.collectAsStateWithLifecycle()
    var stayOfflineChoice by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val stayOffline = stayOfflineChoice ?: strictOffline

    fun refreshReadiness() {
        runtimePermissionsGranted = CallShieldPermissions.hasCorePermissions(context)
        callPermissionsGranted = CallShieldPermissions.hasCallProtectionPermissions(context)
        notificationsGranted = CallShieldPermissions.hasNotificationPermission(context)
        overlayGranted = CallShieldPermissions.canDrawOverlays(context)
        notificationAccessGranted = CallShieldPermissions.hasNotificationListenerAccess(context)
        screenerGranted = CallShieldPermissions.hasCallScreeningRole(roleManager)
    }

    // Android answers a request it won't show again at once, with nothing on
    // screen, so even the first tap after two refusals in an earlier run gets
    // the App info hint, and the button points there from then on.
    val runtimePermissionRequest =
        rememberPermissionRequest(
            R.string.permission_core_in_app_info,
            appInfoFor = CallShieldPermissions.corePermissions,
            hints = permissionHints,
            onAppInfoHint = { runtimePermissionsBlocked = true },
        ) {
            refreshReadiness()
            runtimePermissionsBlocked = false
        }
    val notificationPermissionRequest =
        rememberPermissionRequest(R.string.permission_notifications_in_app_info, hints = permissionHints) {
            refreshReadiness()
        }
    // Points to Default apps with a hint once Android has stopped showing the
    // role prompt, since the request then comes back at once with nothing on screen.
    val screeningRequest =
        rememberRoleRequest(
            R.string.role_call_screening_in_default_apps,
            roleHeld = { CallShieldPermissions.hasCallScreeningRole(roleManager) },
            hints = permissionHints,
        ) {
            refreshReadiness()
        }

    DisposableEffect(lifecycleOwner, context, roleManager) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) refreshReadiness()
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val couldNotOpenMessage = stringResource(R.string.onboarding_could_not_open_settings)

    fun reportLaunchFailure() {
        scope.launch { snackbarHostState.showSnackbar(couldNotOpenMessage) }
    }

    val setupState =
        OnboardingSetupState(
            runtimePermissionsGranted = runtimePermissionsGranted,
            notificationsGranted = notificationsGranted,
            overlayGranted = overlayGranted,
            notificationAccessGranted = notificationAccessGranted,
            screenerGranted = screenerGranted,
            screenerSupported = screenerSupported,
            callPermissionsGranted = callPermissionsGranted,
            callsOnly = callsOnly,
        )

    OnboardingScreenContent(
        setupState = setupState,
        runtimePermissionsBlocked = runtimePermissionsBlocked,
        permissionHints = permissionHints,
        onRequestRuntimePermissions = {
            if (runtimePermissionsBlocked) {
                context.startActivitySafely(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null),
                    ),
                    onFailure = ::reportLaunchFailure,
                )
            } else {
                runtimePermissionRequest(CallShieldPermissions.onboardingRuntimePermissions)
            }
        },
        onRequestScreener = {
            val intent = roleManager?.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
            if (intent == null) {
                reportLaunchFailure()
            } else {
                try {
                    screeningRequest(intent)
                } catch (_: Exception) {
                    reportLaunchFailure()
                }
            }
        },
        onRequestNotifications = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationPermissionRequest(listOf(Manifest.permission.POST_NOTIFICATIONS))
            } else {
                context.startActivitySafely(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    },
                    onFailure = ::reportLaunchFailure,
                )
            }
        },
        onRequestOverlay = {
            context.startActivitySafely(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                ),
                onFailure = ::reportLaunchFailure,
            )
        },
        onRequestNotificationAccess = {
            context.startActivitySafely(
                CallShieldPermissions.notificationAccessIntent(context),
                onFailure = ::reportLaunchFailure,
            )
        },
        onComplete = { onComplete(stayOffline, setupState.skipsTexts) },
        onCallsOnly = { callsOnly = true },
        stayOffline = stayOffline,
        onStayOfflineChange = { stayOfflineChoice = it },
        onApplyProfile = viewModel::applyProfile,
        onUndoProfile = viewModel::undoProfile,
        onOpenAppInfo = {
            context.startActivitySafely(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null),
                ),
                onFailure = ::reportLaunchFailure,
            )
        },
        reviewing = reviewing,
        installSource = installSource,
        installerLabel = installerLabel,
        onOpenReleases = {
            context.startActivitySafely(Intent(Intent.ACTION_VIEW, Uri.parse(FeedTrustNotice.RELEASES_URL)), onFailure = ::reportLaunchFailure)
        },
    )
}

@Composable
internal fun OnboardingScreenContent(
    setupState: OnboardingSetupState,
    onRequestRuntimePermissions: () -> Unit,
    onRequestScreener: () -> Unit,
    onRequestNotifications: () -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestNotificationAccess: () -> Unit,
    onComplete: () -> Unit,
    // Offered when SMS was refused and the call log and contacts weren't.
    onCallsOnly: () -> Unit = {},
    // Offered on the last step, before anything is downloaded (#62).
    stayOffline: Boolean = false,
    onStayOfflineChange: (Boolean) -> Unit = {},
    onApplyProfile: suspend (BlockingProfiles.Profile) -> BlockingProfiles.Snapshot? = { null },
    onUndoProfile: suspend (BlockingProfiles.Snapshot) -> Unit = {},
    runtimePermissionsBlocked: Boolean = false,
    permissionHints: PermissionHints = rememberPermissionHints(),
    onOpenAppInfo: () -> Unit = {},
    // A "Run setup again" review can finish without picking a new level.
    reviewing: Boolean = false,
    installSource: InstallSourceKind = InstallSourceKind.SystemInstaller,
    installerLabel: String? = null,
    onOpenReleases: () -> Unit = {},
) {
    val snackbarHostState = permissionHints.snackbars
    var currentPage by rememberSaveable { mutableIntStateOf(0) }
    var awaitingStep by rememberSaveable { mutableStateOf<OnboardingSetupStep?>(null) }
    var selectedProfile by rememberSaveable { mutableStateOf<BlockingProfiles.Profile?>(null) }
    var profileApplying by remember { mutableStateOf(false) }
    val profileScope = rememberCoroutineScope()
    val profileAppliedMessage = stringResource(R.string.profile_applied)
    val profileFailedMessage = stringResource(R.string.profile_failed)
    val undoLabel = stringResource(R.string.profile_undo)
    val currentStep = onboardingSteps[currentPage]
    val presentation = onboardingPresentation(currentStep, setupState, runtimePermissionsBlocked)
    val pageContentDescription =
        stringResource(R.string.cd_onboarding_page, currentPage + 1, onboardingSteps.size)

    LaunchedEffect(awaitingStep, setupState) {
        val requestedStep = awaitingStep
        if (requestedStep != null && setupState.isComplete(requestedStep)) {
            awaitingStep = null
            if (currentStep == requestedStep && currentPage < onboardingSteps.lastIndex) currentPage++
        }
    }

    fun chooseProfile(profile: BlockingProfiles.Profile) {
        if (profileApplying) return
        val previousSelection = selectedProfile
        profileApplying = true
        profileScope.launch {
            try {
                val snapshot = onApplyProfile(profile)
                selectedProfile = profile
                profileApplying = false
                snackbarHostState.currentSnackbarData?.dismiss()
                if (snapshot != null &&
                    snackbarHostState.showSnackbar(
                        profileAppliedMessage,
                        actionLabel = undoLabel,
                        duration = SnackbarDuration.Long,
                    ) == SnackbarResult.ActionPerformed
                ) {
                    profileApplying = true
                    onUndoProfile(snapshot)
                    selectedProfile = previousSelection
                    profileApplying = false
                }
            } catch (_: Exception) {
                selectedProfile = previousSelection
                profileApplying = false
                snackbarHostState.showSnackbar(profileFailedMessage)
            }
        }
    }

    fun previousStep() {
        awaitingStep = null
        // A second press can land before the first one has redrawn the screen.
        if (currentPage > 0) currentPage--
    }

    // The first step has none before it, so Back there leaves the app, and a
    // review closes from any step (OnboardingScreen).
    val backGesture = rememberPredictiveBack(enabled = currentPage > 0 && !reviewing, onBack = ::previousStep)

    fun runPrimaryAction() {
        when (currentStep) {
            OnboardingSetupStep.Intro -> {
                currentPage++
            }

            OnboardingSetupStep.Review -> {
                if (setupState.isReady) {
                    currentPage++
                } else {
                    val missingStep = setupSteps.firstOrNull { it !in optionalSetupSteps && !setupState.isComplete(it) }
                    currentPage = onboardingSteps.indexOf(missingStep).coerceAtLeast(1)
                }
            }

            OnboardingSetupStep.Profile -> {
                if ((selectedProfile != null || reviewing) && !profileApplying) onComplete()
            }

            else -> {
                if (setupState.isComplete(currentStep)) {
                    currentPage++
                } else {
                    awaitingStep = currentStep
                    when (currentStep) {
                        OnboardingSetupStep.RuntimePermissions -> onRequestRuntimePermissions()

                        OnboardingSetupStep.CallScreening -> onRequestScreener()

                        OnboardingSetupStep.Notifications -> onRequestNotifications()

                        OnboardingSetupStep.Overlay -> onRequestOverlay()

                        OnboardingSetupStep.NotificationAccess -> onRequestNotificationAccess()

                        OnboardingSetupStep.Intro,
                        OnboardingSetupStep.Review,
                        OnboardingSetupStep.Profile,
                        -> Unit
                    }
                }
            }
        }
    }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .then(backGesture)
                .background(MaterialTheme.colorScheme.background)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.onboarding_setup_label).uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = CatGreen,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.onboarding_ready_count, setupState.requiredSetupCount, setupState.requiredSetupTotal),
                style = MaterialTheme.typography.labelMedium,
                color = if (setupState.isReady) CatGreen else CatSubtext,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier =
                Modifier.fillMaxWidth().semantics {
                    // The range starts at 0 so step 1 of 8 reads as 13%, not 0%.
                    progressBarRangeInfo = ProgressBarRangeInfo((currentPage + 1).toFloat(), 0f..onboardingSteps.size.toFloat())
                },
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            onboardingSteps.indices.forEach { index ->
                Box(
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(4.dp)
                            // Flat: a 4dp corner on a 4dp bar is a pill.
                            .background(
                                if (index <= currentPage) presentation.accent else MaterialTheme.colorScheme.surfaceContainerHighest,
                            ),
                )
            }
        }
        Text(
            text = stringResource(R.string.onboarding_step, currentPage + 1, onboardingSteps.size),
            modifier = Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.labelSmall,
            color = CatOverlay,
        )

        AnimatedContent(
            targetState = currentStep,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "onboarding_step",
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .semantics { contentDescription = pageContentDescription },
        ) { step ->
            val stepPresentation = onboardingPresentation(step, setupState, runtimePermissionsBlocked)
            OnboardingStepBody(
                step = step,
                presentation = stepPresentation,
                setupState = setupState,
                selectedProfile = selectedProfile,
                onChooseProfile = ::chooseProfile,
                stayOffline = stayOffline,
                onStayOfflineChange = onStayOfflineChange,
            )
        }

        when (setupHint(currentStep, awaitingStep, setupState, Build.VERSION.SDK_INT, installSource)) {
            SetupHint.RestrictedSettings -> RestrictedSettingsHint(onOpenAppInfo = onOpenAppInfo)
            SetupHint.ReinstallOverThisCopy -> ReinstallHint(installerLabel = installerLabel.orEmpty(), onOpenReleases = onOpenReleases)
            null -> Unit
        }
        PermissionHintsHost(permissionHints)
        Spacer(Modifier.height(8.dp))
        if (currentPage > 0) {
            TextButton(
                onClick = ::previousStep,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.size(7.dp))
                Text(stringResource(R.string.onboarding_back))
            }
            Spacer(Modifier.height(4.dp))
        }
        if (currentPage == 0) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Default.Lock,
                    contentDescription = null,
                    tint = CatGreen,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    stringResource(R.string.onboarding_no_account_required),
                    style = MaterialTheme.typography.bodySmall,
                    color = CatSubtext,
                )
            }
        }
        if (currentStep == OnboardingSetupStep.Profile && selectedProfile == null) {
            // On first setup Finish waits for a level; say so instead of leaving a
            // dimmed button to explain itself. A review can finish without one.
            Text(
                stringResource(if (reviewing) R.string.onboarding_keep_settings_hint else R.string.onboarding_choose_level_hint),
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                style = MaterialTheme.typography.bodySmall,
                color = CatSubtext,
                textAlign = TextAlign.Center,
            )
        }
        PremiumActionButton(
            label = primaryLabel(currentStep, setupState, runtimePermissionsBlocked),
            icon = primaryIcon(currentStep, setupState),
            color = presentation.accent,
            onClick = ::runPrimaryAction,
            enabled = currentStep != OnboardingSetupStep.Profile || ((selectedProfile != null || reviewing) && !profileApplying),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(primaryTag(currentStep)),
        )
        if (currentStep == OnboardingSetupStep.RuntimePermissions && setupState.offersCallsOnly) {
            TextButton(
                onClick = {
                    onCallsOnly()
                    awaitingStep = null
                    currentPage++
                },
                modifier = Modifier.fillMaxWidth().testTag(ONBOARDING_CALLS_ONLY_BUTTON_TAG),
            ) {
                Text(stringResource(R.string.onboarding_calls_only))
            }
            Text(
                stringResource(R.string.onboarding_calls_only_hint),
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodySmall,
                color = CatSubtext,
                textAlign = TextAlign.Center,
            )
        }
        if (currentStep in optionalSetupSteps && !setupState.isComplete(currentStep)) {
            TextButton(
                onClick = {
                    awaitingStep = null
                    currentPage++
                },
                modifier = Modifier.fillMaxWidth().testTag(ONBOARDING_SKIP_OPTIONAL_BUTTON_TAG),
            ) {
                Text(stringResource(R.string.onboarding_skip_optional))
            }
        }
    }
}

/** Points a user whose grant didn't stick at Allow restricted settings in App info. */
@Composable
private fun RestrictedSettingsHint(onOpenAppInfo: () -> Unit) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(
            stringResource(R.string.onboarding_restricted_settings_hint),
            style = MaterialTheme.typography.bodySmall,
            color = CatPeach,
        )
        TextButton(onClick = onOpenAppInfo) {
            Text(stringResource(R.string.onboarding_open_app_info))
        }
    }
}

/** Points a user whose SMS and call log grant flips back to Deny at installing the APK over this copy. */
@Composable
private fun ReinstallHint(
    installerLabel: String,
    onOpenReleases: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(
            stringResource(R.string.onboarding_reinstall_hint, installerLabel),
            style = MaterialTheme.typography.bodySmall,
            color = CatPeach,
        )
        TextButton(onClick = onOpenReleases) {
            Text(stringResource(R.string.onboarding_get_apk))
        }
    }
}

private data class OnboardingPresentation(
    val icon: ImageVector,
    val title: String,
    val body: String,
    val instruction: String?,
    val accent: Color,
)

@Composable
private fun onboardingPresentation(
    step: OnboardingSetupStep,
    setupState: OnboardingSetupState,
    runtimePermissionsBlocked: Boolean,
): OnboardingPresentation =
    when (step) {
        OnboardingSetupStep.Intro -> {
            OnboardingPresentation(
                Icons.Default.Shield,
                stringResource(R.string.onboarding_guided_title),
                stringResource(R.string.onboarding_guided_body),
                null,
                CatTeal,
            )
        }

        OnboardingSetupStep.RuntimePermissions -> {
            OnboardingPresentation(
                Icons.Default.Security,
                stringResource(R.string.onboarding_runtime_title),
                stringResource(R.string.onboarding_runtime_body),
                if (runtimePermissionsBlocked) {
                    stringResource(R.string.onboarding_runtime_settings_instruction)
                } else {
                    stringResource(R.string.onboarding_runtime_instruction)
                },
                CatBlue,
            )
        }

        OnboardingSetupStep.CallScreening -> {
            OnboardingPresentation(
                Icons.AutoMirrored.Filled.PhoneCallback,
                stringResource(R.string.onboarding_call_screening_title),
                if (setupState.screenerSupported) {
                    stringResource(R.string.onboarding_call_screening_body)
                } else {
                    stringResource(R.string.onboarding_screener_unavailable_detail)
                },
                if (setupState.screenerSupported) {
                    stringResource(R.string.onboarding_call_screening_instruction)
                } else {
                    null
                },
                CatMauve,
            )
        }

        OnboardingSetupStep.Notifications -> {
            OnboardingPresentation(
                Icons.Default.Notifications,
                stringResource(R.string.onboarding_notifications_title),
                stringResource(R.string.onboarding_notifications_body),
                stringResource(R.string.onboarding_notifications_instruction),
                CatPeach,
            )
        }

        OnboardingSetupStep.Overlay -> {
            OnboardingPresentation(
                Icons.Default.Layers,
                stringResource(R.string.onboarding_overlay_title),
                stringResource(R.string.onboarding_overlay_body),
                stringResource(R.string.onboarding_overlay_instruction),
                CatBlue,
            )
        }

        OnboardingSetupStep.NotificationAccess -> {
            OnboardingPresentation(
                Icons.Default.NotificationsActive,
                stringResource(R.string.onboarding_notification_access_title),
                stringResource(R.string.onboarding_notification_access_body),
                stringResource(R.string.onboarding_notification_access_instruction),
                CatYellow,
            )
        }

        OnboardingSetupStep.Review -> {
            OnboardingPresentation(
                Icons.Default.VerifiedUser,
                if (setupState.isReady) {
                    stringResource(R.string.onboarding_review_ready_title)
                } else {
                    stringResource(R.string.onboarding_review_missing_title)
                },
                if (setupState.isReady) {
                    stringResource(R.string.onboarding_review_ready_body)
                } else {
                    stringResource(R.string.onboarding_review_missing_body)
                },
                null,
                if (setupState.isReady) CatGreen else CatYellow,
            )
        }

        OnboardingSetupStep.Profile -> {
            OnboardingPresentation(
                Icons.Default.Shield,
                stringResource(R.string.onboarding_profile_title),
                stringResource(R.string.onboarding_profile_body),
                null,
                CatGreen,
            )
        }
    }

@Composable
private fun OnboardingStepBody(
    step: OnboardingSetupStep,
    presentation: OnboardingPresentation,
    setupState: OnboardingSetupState,
    selectedProfile: BlockingProfiles.Profile?,
    onChooseProfile: (BlockingProfiles.Profile) -> Unit,
    stayOffline: Boolean,
    onStayOfflineChange: (Boolean) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 22.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        if (step == OnboardingSetupStep.Intro) {
            Image(
                painter = painterResource(R.drawable.ic_callshield_brand_art),
                contentDescription = stringResource(R.string.app_name),
                modifier = Modifier.size(84.dp),
            )
        } else {
            Icon(
                imageVector = presentation.icon,
                contentDescription = null,
                tint = presentation.accent,
                modifier = Modifier.size(42.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        if (step == OnboardingSetupStep.Intro) {
            SectionHeader(stringResource(R.string.onboarding_private_by_design), CatGreen)
            Spacer(Modifier.height(10.dp))
        }
        Text(
            text = presentation.title,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = CatText,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = presentation.body,
            style = MaterialTheme.typography.bodyLarge,
            color = CatSubtext,
        )
        Spacer(Modifier.height(22.dp))

        when (step) {
            OnboardingSetupStep.Intro -> {
                OnboardingIntroDetails()
            }

            OnboardingSetupStep.Review -> {
                OnboardingReview(setupState)
            }

            OnboardingSetupStep.Profile -> {
                OnboardingProfileOptions(selectedProfile, onChooseProfile)
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                        SettingsToggle(
                            title = stringResource(R.string.onboarding_stay_offline),
                            subtitle = stringResource(R.string.onboarding_stay_offline_desc),
                            icon = Icons.Default.CloudOff,
                            checked = stayOffline,
                            toggleTag = ONBOARDING_STAY_OFFLINE_TAG,
                            onCheckedChange = onStayOfflineChange,
                        )
                    }
                }
            }

            else -> {
                OnboardingVerification(
                    complete = setupState.isComplete(step),
                    unsupported = step == OnboardingSetupStep.CallScreening && !setupState.screenerSupported,
                    optional = step in optionalSetupSteps,
                    accent = presentation.accent,
                    callsOnly = step == OnboardingSetupStep.RuntimePermissions && setupState.skipsTexts,
                )
                presentation.instruction?.let { instruction ->
                    Spacer(Modifier.height(18.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(ShapeXl),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = stringResource(R.string.onboarding_what_happens_next),
                                style = MaterialTheme.typography.labelLarge,
                                color = CatText,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = instruction,
                                style = MaterialTheme.typography.bodyMedium,
                                color = CatSubtext,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OnboardingProfileOptions(
    selectedProfile: BlockingProfiles.Profile?,
    onChooseProfile: (BlockingProfiles.Profile) -> Unit,
) {
    val options =
        listOf(
            Triple(BlockingProfiles.Profile.WORK, R.string.onboarding_profile_recommended, ONBOARDING_PROFILE_RECOMMENDED_TAG),
            Triple(BlockingProfiles.Profile.MAX, R.string.onboarding_profile_strict, ONBOARDING_PROFILE_STRICT_TAG),
            Triple(BlockingProfiles.Profile.CONTACTS_ONLY, R.string.dashboard_profile_contacts_only, ONBOARDING_PROFILE_CONTACTS_ONLY_TAG),
        )
    options.forEach { (profile, labelRes, tag) ->
        val selected = selectedProfile == profile
        val accent =
            when (profile) {
                BlockingProfiles.Profile.WORK -> CatGreen
                BlockingProfiles.Profile.MAX -> CatRed
                else -> CatBlue
            }
        Surface(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectable(selected = selected, role = Role.RadioButton) { onChooseProfile(profile) }
                    .testTag(tag),
            color =
                if (selected) {
                    accent.copy(alpha = 0.08f).compositeOver(MaterialTheme.colorScheme.surfaceContainerLow)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerLow
                },
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, if (selected) accent else CatOverlay.copy(alpha = 0.35f)),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier.size(38.dp).background(accent.copy(alpha = 0.14f), RoundedCornerShape(ShapeMd)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (profile == BlockingProfiles.Profile.CONTACTS_ONLY) Icons.Default.VerifiedUser else Icons.Default.Shield,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(23.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(labelRes),
                        color = if (selected) accent else CatText,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(8.dp))
                    val details =
                        listOf(
                            R.string.profile_detail_calls to
                                (if (profile.settings.contactsOnly) R.string.profile_detail_contacts else R.string.profile_detail_spam),
                            R.string.profile_detail_texts to R.string.profile_detail_flagged,
                            R.string.profile_detail_hidden to
                                (if (profile.settings.blockHidden) R.string.profile_detail_blocked else R.string.profile_detail_allowed),
                            R.string.profile_detail_quiet to
                                (if (profile.settings.quietHours) R.string.profile_detail_on else R.string.profile_detail_off),
                            R.string.profile_detail_checks to
                                (if (profile.settings.aggressive) R.string.profile_detail_aggressive else R.string.profile_detail_standard),
                        )
                    details.forEach { (labelRes, valueRes) ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(stringResource(labelRes), color = CatSubtext, style = MaterialTheme.typography.bodySmall)
                            Text(
                                text = stringResource(valueRes),
                                modifier = Modifier.weight(1f),
                                color = CatText,
                                style = MaterialTheme.typography.bodySmall,
                                textAlign = TextAlign.End,
                            )
                        }
                    }
                }
                RadioButton(selected = selected, onClick = null)
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun OnboardingIntroDetails() {
    Text(
        text = stringResource(R.string.onboarding_intro_time),
        style = MaterialTheme.typography.titleSmall,
        color = CatTeal,
        fontWeight = FontWeight.SemiBold,
    )
    Spacer(Modifier.height(18.dp))
    LedgerCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            OnboardingPlainRow(Icons.Default.Security, stringResource(R.string.onboarding_intro_private))
            GradientDivider()
            OnboardingPlainRow(Icons.AutoMirrored.Filled.OpenInNew, stringResource(R.string.onboarding_intro_guided))
            GradientDivider()
            OnboardingPlainRow(Icons.Default.CheckCircle, stringResource(R.string.onboarding_intro_verified))
        }
    }
}

@Composable
private fun OnboardingVerification(
    complete: Boolean,
    unsupported: Boolean,
    optional: Boolean,
    accent: Color,
    callsOnly: Boolean,
) {
    val color = if (complete) CatGreen else accent
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = if (complete) Icons.Default.CheckCircle else Icons.AutoMirrored.Filled.OpenInNew,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.size(10.dp))
        Column {
            Text(
                text =
                    when {
                        unsupported -> stringResource(R.string.onboarding_not_supported_verified)
                        callsOnly -> stringResource(R.string.onboarding_calls_only)
                        complete -> stringResource(R.string.onboarding_android_verified)
                        optional -> stringResource(R.string.onboarding_optional)
                        else -> stringResource(R.string.onboarding_action_needed)
                    },
                style = MaterialTheme.typography.titleSmall,
                color = color,
                fontWeight = FontWeight.SemiBold,
            )
            if (!complete) {
                Text(
                    text = stringResource(if (optional) R.string.onboarding_optional_hint else R.string.onboarding_return_to_verify),
                    style = MaterialTheme.typography.bodySmall,
                    color = CatSubtext,
                )
            }
        }
    }
}

@Composable
private fun OnboardingReview(setupState: OnboardingSetupState) {
    OnboardingReviewRow(
        stringResource(R.string.onboarding_runtime_title),
        setupState.isComplete(OnboardingSetupStep.RuntimePermissions),
        readyRes = if (setupState.skipsTexts) R.string.onboarding_calls_only else R.string.onboarding_ready,
    )
    OnboardingReviewRow(
        stringResource(R.string.onboarding_call_screening_title),
        setupState.isComplete(OnboardingSetupStep.CallScreening),
        unsupported = !setupState.screenerSupported,
    )
    OnboardingReviewRow(
        stringResource(R.string.onboarding_notifications_title),
        setupState.notificationsGranted,
        optional = OnboardingSetupStep.Notifications in optionalSetupSteps,
        degradedModeRes = R.string.permission_contract_degraded_post_notifications,
    )
    OnboardingReviewRow(
        stringResource(R.string.onboarding_overlay_title),
        setupState.overlayGranted,
        optional = OnboardingSetupStep.Overlay in optionalSetupSteps,
        degradedModeRes = R.string.permission_contract_degraded_overlay,
    )
    OnboardingReviewRow(
        stringResource(R.string.onboarding_notification_access_title),
        setupState.notificationAccessGranted,
        optional = OnboardingSetupStep.NotificationAccess in optionalSetupSteps,
        degradedModeRes = CallShieldPermissions.notificationAccessModeRes(),
    )
}

@Composable
private fun OnboardingReviewRow(
    label: String,
    complete: Boolean,
    unsupported: Boolean = false,
    optional: Boolean = false,
    degradedModeRes: Int? = null,
    readyRes: Int = R.string.onboarding_ready,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (complete) Icons.Default.Check else Icons.AutoMirrored.Filled.OpenInNew,
            contentDescription = null,
            tint = if (complete) CatGreen else CatYellow,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.size(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = CatText, fontWeight = FontWeight.Medium)
            if (optional && !complete && degradedModeRes != null) {
                Text(stringResource(degradedModeRes), style = MaterialTheme.typography.bodySmall, color = CatSubtext)
            }
        }
        Text(
            text =
                when {
                    unsupported || (optional && !complete) -> stringResource(R.string.onboarding_skipped)
                    complete -> stringResource(readyRes)
                    else -> stringResource(R.string.onboarding_needed)
                },
            style = MaterialTheme.typography.labelMedium,
            color = if (complete) CatGreen else CatYellow,
        )
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
}

@Composable
private fun OnboardingPlainRow(
    icon: ImageVector,
    label: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = CatTeal, modifier = Modifier.size(20.dp))
        Spacer(Modifier.size(12.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, color = CatText)
    }
}

@Composable
private fun primaryLabel(
    step: OnboardingSetupStep,
    setupState: OnboardingSetupState,
    runtimePermissionsBlocked: Boolean,
): String =
    when {
        step == OnboardingSetupStep.Intro -> {
            stringResource(R.string.onboarding_start_setup)
        }

        step == OnboardingSetupStep.Profile -> {
            stringResource(R.string.onboarding_finish_setup)
        }

        step == OnboardingSetupStep.Review && setupState.isReady -> {
            stringResource(R.string.onboarding_continue)
        }

        step == OnboardingSetupStep.Review -> {
            stringResource(R.string.onboarding_fix_missing)
        }

        setupState.isComplete(step) -> {
            stringResource(R.string.onboarding_continue)
        }

        step == OnboardingSetupStep.RuntimePermissions && runtimePermissionsBlocked -> {
            stringResource(R.string.onboarding_open_app_permissions)
        }

        step == OnboardingSetupStep.RuntimePermissions -> {
            stringResource(R.string.onboarding_allow_permissions)
        }

        step == OnboardingSetupStep.CallScreening -> {
            stringResource(R.string.onboarding_choose_callshield)
        }

        step == OnboardingSetupStep.Notifications -> {
            stringResource(R.string.onboarding_enable_notifications)
        }

        step == OnboardingSetupStep.Overlay -> {
            stringResource(R.string.onboarding_open_display_settings)
        }

        step == OnboardingSetupStep.NotificationAccess -> {
            stringResource(R.string.onboarding_open_notification_access)
        }

        else -> {
            stringResource(R.string.onboarding_continue)
        }
    }

private fun primaryIcon(
    step: OnboardingSetupStep,
    setupState: OnboardingSetupState,
): ImageVector =
    when {
        step == OnboardingSetupStep.Profile -> Icons.Default.Check
        setupState.isComplete(step) -> Icons.AutoMirrored.Filled.ArrowForward
        else -> Icons.AutoMirrored.Filled.OpenInNew
    }

internal fun primaryTag(step: OnboardingSetupStep): String =
    when (step) {
        OnboardingSetupStep.RuntimePermissions -> ONBOARDING_CORE_PERMISSIONS_BUTTON_TAG
        OnboardingSetupStep.CallScreening -> ONBOARDING_SCREENER_BUTTON_TAG
        OnboardingSetupStep.Notifications -> ONBOARDING_NOTIFICATIONS_BUTTON_TAG
        OnboardingSetupStep.Overlay -> ONBOARDING_OVERLAY_BUTTON_TAG
        OnboardingSetupStep.NotificationAccess -> ONBOARDING_NOTIFICATION_ACCESS_BUTTON_TAG
        OnboardingSetupStep.Review -> ONBOARDING_PRIMARY_ACTION_TAG
        OnboardingSetupStep.Profile -> ONBOARDING_FINISH_BUTTON_TAG
        OnboardingSetupStep.Intro -> ONBOARDING_PRIMARY_ACTION_TAG
    }
