package com.sysadmindoc.callshield.ui.screens.onboarding

import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.permissions.InstallSourceKind
import com.sysadmindoc.callshield.permissions.PermissionCapabilityId
import com.sysadmindoc.callshield.permissions.PermissionCapabilityPriority

internal enum class OnboardingSetupStep {
    Intro,
    RuntimePermissions,
    CallScreening,
    Notifications,
    Overlay,
    NotificationAccess,
    Review,
    Profile,
}

internal data class OnboardingSetupState(
    val runtimePermissionsGranted: Boolean,
    val notificationsGranted: Boolean,
    val overlayGranted: Boolean,
    val notificationAccessGranted: Boolean,
    val screenerGranted: Boolean,
    val screenerSupported: Boolean,
    /** Call log and contacts, without the texts [runtimePermissionsGranted] also covers. */
    val callPermissionsGranted: Boolean = runtimePermissionsGranted,
    /** The person chose to go on without SMS. */
    val callsOnly: Boolean = false,
) {
    /** Only SMS is missing, so setup offers to go on with calls alone. */
    val offersCallsOnly: Boolean get() = callPermissionsGranted && !runtimePermissionsGranted && !callsOnly

    /** Setup finishes with text checks off. SMS given after all puts them back. */
    val skipsTexts: Boolean get() = callsOnly && callPermissionsGranted && !runtimePermissionsGranted

    fun isComplete(step: OnboardingSetupStep): Boolean =
        when (step) {
            OnboardingSetupStep.Intro,
            OnboardingSetupStep.Review,
            OnboardingSetupStep.Profile,
            -> true

            OnboardingSetupStep.RuntimePermissions -> runtimePermissionsGranted || skipsTexts

            OnboardingSetupStep.CallScreening -> !screenerSupported || screenerGranted

            OnboardingSetupStep.Notifications -> notificationsGranted

            OnboardingSetupStep.Overlay -> overlayGranted

            OnboardingSetupStep.NotificationAccess -> notificationAccessGranted
        }

    val completedSetupCount: Int
        get() = setupSteps.count(::isComplete)

    val requiredSetupCount: Int
        get() = setupSteps.count { it !in optionalSetupSteps && isComplete(it) }

    val requiredSetupTotal: Int
        get() = setupSteps.count { it !in optionalSetupSteps }

    val isReady: Boolean
        get() = requiredSetupCount == requiredSetupTotal
}

internal val onboardingSteps = OnboardingSetupStep.entries

/**
 * The Android release from which a step's permission is a restricted setting
 * for an app installed outside an app store: notification access from
 * Android 13, the overlay and the SMS permissions from Android 15. Until the
 * user allows restricted settings in App info, the grant screen refuses, so
 * offering it again changes nothing. Call screening and notifications aren't
 * restricted.
 */
private fun restrictedFromSdk(step: OnboardingSetupStep): Int? =
    when (step) {
        OnboardingSetupStep.NotificationAccess -> ANDROID_13

        OnboardingSetupStep.Overlay, OnboardingSetupStep.RuntimePermissions -> ANDROID_15

        OnboardingSetupStep.Intro,
        OnboardingSetupStep.CallScreening,
        OnboardingSetupStep.Notifications,
        OnboardingSetupStep.Review,
        OnboardingSetupStep.Profile,
        -> null
    }

private const val ANDROID_13 = 33
private const val ANDROID_15 = 35

/**
 * Whether the step on screen should point at Allow restricted settings: the
 * user was sent to grant it, came back without it, and this Android release
 * can restrict it. GrapheneOS and Calyx users hit this (issue #21).
 */
internal fun restrictedSettingsHintApplies(
    step: OnboardingSetupStep,
    awaitingStep: OnboardingSetupStep?,
    state: OnboardingSetupState,
    sdkInt: Int,
): Boolean {
    val restrictedFrom = restrictedFromSdk(step) ?: return false
    return sdkInt >= restrictedFrom && awaitingStep == step && !state.isComplete(step)
}

internal enum class SetupHint {
    /** Allow restricted settings from App info's three-dot menu. */
    RestrictedSettings,

    /** Install the GitHub APK over this copy with the Files app (issue #39). */
    ReinstallOverThisCopy,
}

/**
 * The hint the step on screen gets once a grant didn't stick, if any. SMS and
 * call log from an installer that may not allowlist them flip back to Deny on
 * every release CallShield runs on, and Allow restricted settings can't lift
 * that, so the reinstall wins for that step.
 */
internal fun setupHint(
    step: OnboardingSetupStep,
    awaitingStep: OnboardingSetupStep?,
    state: OnboardingSetupState,
    sdkInt: Int,
    installSource: InstallSourceKind,
): SetupHint? =
    when {
        step == OnboardingSetupStep.RuntimePermissions &&
            installSource == InstallSourceKind.OtherInstaller &&
            awaitingStep == step &&
            !state.isComplete(step) -> SetupHint.ReinstallOverThisCopy

        restrictedSettingsHintApplies(step, awaitingStep, state, sdkInt) -> SetupHint.RestrictedSettings

        else -> null
    }

internal val setupSteps =
    listOf(
        OnboardingSetupStep.RuntimePermissions,
        OnboardingSetupStep.CallScreening,
        OnboardingSetupStep.Notifications,
        OnboardingSetupStep.Overlay,
        OnboardingSetupStep.NotificationAccess,
    )

internal val optionalSetupSteps: Set<OnboardingSetupStep> =
    CallShieldPermissions.permissionCapabilityContracts
        .filter { it.priority == PermissionCapabilityPriority.Recommended }
        .mapNotNull { contract ->
            when (contract.id) {
                PermissionCapabilityId.PostNotifications -> OnboardingSetupStep.Notifications
                PermissionCapabilityId.Overlay -> OnboardingSetupStep.Overlay
                PermissionCapabilityId.NotificationAccess -> OnboardingSetupStep.NotificationAccess
                else -> null
            }
        }.toSet()
