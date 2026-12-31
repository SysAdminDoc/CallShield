package com.sysadmindoc.callshield.ui.screens.main

import androidx.annotation.StringRes
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.util.CallerVerification

internal enum class DashboardHeroMode {
    Active,
    SetupNeeded,
    Disabled,
}

internal data class DashboardStatusModel(
    val protectionEnabled: Boolean,
    val shieldActive: Boolean,
    val permissionsReady: Boolean,
    val callProtectionReady: Boolean,
    val smsProtectionReady: Boolean,
    val requiredSetupComplete: Int,
    val requiredSetupTotal: Int,
    val optionalSetupComplete: Int,
    val optionalSetupTotal: Int,
    val setupComplete: Boolean,
    val heroMode: DashboardHeroMode,
)

/**
 * The required setup steps, counted the same way on Home and in Settings:
 * phone and message access, and the call screener when call blocking is on.
 * The spam database is data, not a grant, so Home checks it separately.
 */
internal data class SetupProgress(
    val done: Int,
    val total: Int,
) {
    val complete: Boolean get() = done == total
}

internal fun requiredSetupProgress(
    permissionsReady: Boolean,
    screenerReadyForCurrentMode: Boolean,
): SetupProgress = SetupProgress(done = listOf(permissionsReady, screenerReadyForCurrentMode).count { it }, total = 2)

/** The detection toggles Home counts as engines. */
internal data class EngineToggles(
    val stirShaken: Boolean,
    val heuristics: Boolean,
    val smsContent: Boolean,
    val neighborSpoof: Boolean,
    val mlScorer: Boolean,
    val rcsFilter: Boolean,
    val freqEscalation: Boolean,
)

/** Which ways in can reach the checks: screened calls, received texts, and RCS notifications. */
internal data class ProtectionPaths(
    val calls: Boolean,
    val texts: Boolean,
    val rcs: Boolean,
) {
    val messages: Boolean get() = texts || rcs
    val any: Boolean get() = calls || messages
}

internal fun protectionPaths(
    blockCallsEnabled: Boolean,
    callScreenerReady: Boolean,
    blockSmsEnabled: Boolean,
    smsPermissionsReady: Boolean,
    rcsFilter: Boolean,
    notificationAccessGranted: Boolean,
): ProtectionPaths =
    ProtectionPaths(
        calls = blockCallsEnabled && callScreenerReady,
        texts = blockSmsEnabled && smsPermissionsReady,
        rcs = blockSmsEnabled && rcsFilter && notificationAccessGranted,
    )

/**
 * Engines that can run right now. A toggle only counts when a call or message
 * can reach it: STIR/SHAKEN, neighbor spoofing and repeat-caller escalation
 * see screened calls, content rules see texts, and heuristics, the model and
 * the database see both. Home used to count every toggle plus the database.
 * STIR/SHAKEN also needs Android 11, the first version that hands apps the
 * carrier's verdict ([stirAvailable]).
 */
internal fun runnableEngineCount(
    toggles: EngineToggles,
    paths: ProtectionPaths,
    spamDatabaseReady: Boolean,
    stirAvailable: Boolean = CallerVerification.supported(),
): Int =
    listOf(
        spamDatabaseReady && paths.any,
        toggles.stirShaken && stirAvailable && paths.calls,
        toggles.heuristics && paths.any,
        toggles.smsContent && paths.messages,
        toggles.neighborSpoof && toggles.heuristics && paths.calls,
        toggles.mlScorer && paths.any,
        paths.rcs,
        toggles.freqEscalation && paths.calls,
    ).count { it }

/**
 * RCS filtering, push-alert caller trust and meeting mode all read
 * notifications, and two of them are on by default, so Home asks for access
 * whenever one of them is on without it. Where Android holds code texts back
 * ([codeTextsHeld]), message filtering is also what sees a code in time, with
 * text blocking on or off.
 */
internal fun notificationAccessNeeded(
    rcsFilter: Boolean,
    blockSmsEnabled: Boolean,
    pushAlert: Boolean,
    meetingMode: Boolean,
    notificationAccessGranted: Boolean,
    codeTextsHeld: Boolean = false,
): Boolean = !notificationAccessGranted && ((rcsFilter && (blockSmsEnabled || codeTextsHeld)) || pushAlert || meetingMode)

/**
 * Home's headline. With every setup step done and only the database still to
 * come, as in the first moments after setup, it doesn't ask for setup again.
 */
@StringRes
internal fun dashboardHeroTitle(
    status: DashboardStatusModel,
    spamDatabaseReady: Boolean,
): Int =
    when (status.heroMode) {
        DashboardHeroMode.Active -> R.string.dashboard_protection_active
        DashboardHeroMode.SetupNeeded -> if (waitsForDatabase(status, spamDatabaseReady)) R.string.dashboard_database_waiting else R.string.dashboard_setup_needed
        DashboardHeroMode.Disabled -> R.string.dashboard_protection_disabled
    }

/** Every setup step is done, and only the spam database isn't there yet. */
internal fun waitsForDatabase(
    status: DashboardStatusModel,
    spamDatabaseReady: Boolean,
): Boolean = status.protectionEnabled && status.requiredSetupComplete == status.requiredSetupTotal && !spamDatabaseReady

/** Why Home asks for notification access. The missed codes come first: they're what a scam call is after. */
@StringRes
internal fun notificationAccessNeededDetail(
    rcsFilter: Boolean,
    codeTextsHeld: Boolean,
): Int =
    if (rcsFilter && codeTextsHeld) {
        R.string.dashboard_notification_access_needed_codes
    } else {
        R.string.dashboard_notification_access_needed_short
    }

internal fun buildDashboardStatusModel(
    blockCallsEnabled: Boolean,
    blockSmsEnabled: Boolean,
    callPermissionsReady: Boolean,
    smsPermissionsReady: Boolean,
    permissionsReady: Boolean,
    spamDatabaseReady: Boolean,
    callScreenerReady: Boolean,
    overlayGranted: Boolean,
    notificationsGranted: Boolean,
): DashboardStatusModel {
    val protectionEnabled = blockCallsEnabled || blockSmsEnabled
    val callProtectionReady = !blockCallsEnabled || (callPermissionsReady && spamDatabaseReady && callScreenerReady)
    val smsProtectionReady = !blockSmsEnabled || (smsPermissionsReady && spamDatabaseReady)
    val shieldActive = protectionEnabled && callProtectionReady && smsProtectionReady

    val setupProgress = requiredSetupProgress(permissionsReady, screenerReadyForCurrentMode = !blockCallsEnabled || callScreenerReady)
    val requiredSetupComplete = setupProgress.done
    val requiredSetupTotal = setupProgress.total
    val optionalSetupComplete = listOf(overlayGranted, notificationsGranted).count { it }
    val optionalSetupTotal = 2
    val setupComplete = setupProgress.complete && spamDatabaseReady

    val heroMode =
        when {
            shieldActive -> DashboardHeroMode.Active
            protectionEnabled && !setupComplete -> DashboardHeroMode.SetupNeeded
            else -> DashboardHeroMode.Disabled
        }

    return DashboardStatusModel(
        protectionEnabled = protectionEnabled,
        shieldActive = shieldActive,
        permissionsReady = permissionsReady,
        callProtectionReady = callProtectionReady,
        smsProtectionReady = smsProtectionReady,
        requiredSetupComplete = requiredSetupComplete,
        requiredSetupTotal = requiredSetupTotal,
        optionalSetupComplete = optionalSetupComplete,
        optionalSetupTotal = optionalSetupTotal,
        setupComplete = setupComplete,
        heroMode = heroMode,
    )
}
