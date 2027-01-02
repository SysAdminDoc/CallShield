package com.sysadmindoc.callshield.permissions

import android.Manifest
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.service.RcsNotificationListener

enum class PermissionCapabilityId {
    CallScreeningRole,
    ReadCallLog,
    ReadContacts,
    ReadSms,
    ReceiveSms,
    ReadPhoneState,
    AnswerPhoneCalls,
    Overlay,
    NotificationAccess,
    PostNotifications,
}

enum class PermissionCapabilityKind {
    RuntimePermission,
    AndroidRole,
    SpecialAccess,
}

enum class PermissionCapabilityPriority {
    Required,
    Recommended,
}

enum class PermissionCapabilityStatus {
    Ready,
    Advisory,
    Degraded,
    Unsupported,
}

data class PermissionCapabilityContract(
    val id: PermissionCapabilityId,
    val kind: PermissionCapabilityKind,
    val nameRes: Int,
    val grantedDetailRes: Int,
    val degradedDetailRes: Int,
    val degradedModeRes: Int,
    val recoveryHintRes: Int,
    val priority: PermissionCapabilityPriority,
    val manifestPermission: String? = null,
    val readyWhenRuntimePermissionNotRequired: Boolean = false,
    val unsupportedDetailRes: Int = degradedDetailRes,
    val advisoryDetailRes: Int = grantedDetailRes,
)

data class PermissionReadinessSnapshot(
    val grantedPermissions: Set<String> = emptySet(),
    val callScreeningRoleHeld: Boolean = false,
    val callScreeningRoleAvailable: Boolean = true,
    val overlayGranted: Boolean = false,
    val notificationAccessGranted: Boolean = false,
    val postNotificationsRuntimeRequired: Boolean = true,
    val smsInterceptionAdvisory: Boolean = false,
    /** ANSWER_PHONE_CALLS is only needed while "Answer & hang up blocked calls" or the call time limit is on. */
    val answerHangUpEnabled: Boolean = false,
    /** The call time limit ends calls with ANSWER_PHONE_CALLS too. */
    val callTimeLimitEnabled: Boolean = false,
    /** This phone holds code texts back from apps, see [CallShieldPermissions.codeTextsHeld]. */
    val codeTextsHeld: Boolean = false,
)

data class PermissionCapabilityState(
    val contract: PermissionCapabilityContract,
    val status: PermissionCapabilityStatus,
    val detailRes: Int,
    val recoveryHintRes: Int? = null,
    /** What a missing grant stops, for this phone's settings. */
    val modeRes: Int = contract.degradedModeRes,
) {
    val passed: Boolean = status == PermissionCapabilityStatus.Ready
}

object CallShieldPermissions {
    /** Android 16 limits ordered-broadcast priority to receivers in one process. */
    const val SMS_BROADCAST_ORDERING_ADVISORY_API = 36

    /** Android 17 hands texts in a code format to other apps three hours late, whatever they target. */
    const val CODE_TEXTS_HELD_API = 37

    val callProtectionPermissions =
        listOf(
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_CONTACTS,
        )

    val smsProtectionPermissions =
        listOf(
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_SMS,
            Manifest.permission.RECEIVE_SMS,
        )

    val corePermissions = (callProtectionPermissions + smsProtectionPermissions).distinct()

    val compatibilityPermissions =
        listOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.ANSWER_PHONE_CALLS,
        )

    /**
     * Runtime grants requested during first-run setup. Keeping this list next
     * to the capability contract prevents onboarding from silently omitting a
     * permission that the live call path expects on some Android builds.
     *
     * ANSWER_PHONE_CALLS is deliberately NOT requested here: it is asked for
     * only when the user enables "Answer & hang up blocked calls" in
     * Settings, so users who never enable that feature are never prompted
     * for it.
     */
    val onboardingRuntimePermissions =
        (corePermissions + listOf(Manifest.permission.READ_PHONE_STATE)).distinct()

    val permissionCapabilityContracts =
        listOf(
            PermissionCapabilityContract(
                id = PermissionCapabilityId.ReadCallLog,
                kind = PermissionCapabilityKind.RuntimePermission,
                nameRes = R.string.protection_test_perm_name_call_log,
                grantedDetailRes = R.string.protection_test_perm_granted,
                degradedDetailRes = R.string.protection_test_perm_not_granted,
                degradedModeRes = R.string.permission_contract_degraded_call_log,
                recoveryHintRes = R.string.protection_test_fix_permissions,
                priority = PermissionCapabilityPriority.Required,
                manifestPermission = Manifest.permission.READ_CALL_LOG,
            ),
            PermissionCapabilityContract(
                id = PermissionCapabilityId.ReadContacts,
                kind = PermissionCapabilityKind.RuntimePermission,
                nameRes = R.string.protection_test_perm_name_contacts,
                grantedDetailRes = R.string.protection_test_perm_granted,
                degradedDetailRes = R.string.protection_test_perm_not_granted,
                degradedModeRes = R.string.permission_contract_degraded_contacts,
                recoveryHintRes = R.string.protection_test_fix_permissions,
                priority = PermissionCapabilityPriority.Required,
                manifestPermission = Manifest.permission.READ_CONTACTS,
            ),
            PermissionCapabilityContract(
                id = PermissionCapabilityId.ReadSms,
                kind = PermissionCapabilityKind.RuntimePermission,
                nameRes = R.string.protection_test_perm_name_sms,
                grantedDetailRes = R.string.protection_test_perm_granted,
                degradedDetailRes = R.string.protection_test_perm_not_granted,
                degradedModeRes = R.string.permission_contract_degraded_read_sms,
                recoveryHintRes = R.string.protection_test_fix_permissions,
                priority = PermissionCapabilityPriority.Required,
                manifestPermission = Manifest.permission.READ_SMS,
            ),
            PermissionCapabilityContract(
                id = PermissionCapabilityId.ReceiveSms,
                kind = PermissionCapabilityKind.RuntimePermission,
                nameRes = R.string.protection_test_perm_name_incoming_sms,
                grantedDetailRes = R.string.protection_test_perm_granted,
                degradedDetailRes = R.string.protection_test_perm_not_granted,
                degradedModeRes = R.string.permission_contract_degraded_receive_sms,
                recoveryHintRes = R.string.protection_test_fix_permissions,
                priority = PermissionCapabilityPriority.Required,
                manifestPermission = Manifest.permission.RECEIVE_SMS,
                advisoryDetailRes = R.string.permission_contract_advisory_receive_sms,
            ),
            PermissionCapabilityContract(
                id = PermissionCapabilityId.CallScreeningRole,
                kind = PermissionCapabilityKind.AndroidRole,
                nameRes = R.string.protection_test_call_screener_role,
                grantedDetailRes = R.string.protection_test_screener_yes,
                degradedDetailRes = R.string.protection_test_screener_no,
                degradedModeRes = R.string.permission_contract_degraded_call_screening,
                recoveryHintRes = R.string.protection_test_fix_screener,
                priority = PermissionCapabilityPriority.Required,
                unsupportedDetailRes = R.string.permission_contract_call_screening_unsupported,
            ),
            PermissionCapabilityContract(
                id = PermissionCapabilityId.ReadPhoneState,
                kind = PermissionCapabilityKind.RuntimePermission,
                nameRes = R.string.protection_test_perm_name_phone_state,
                grantedDetailRes = R.string.protection_test_perm_granted,
                degradedDetailRes = R.string.protection_test_perm_not_granted,
                degradedModeRes = R.string.permission_contract_degraded_phone_state,
                recoveryHintRes = R.string.protection_test_fix_permissions,
                priority = PermissionCapabilityPriority.Recommended,
                manifestPermission = Manifest.permission.READ_PHONE_STATE,
            ),
            PermissionCapabilityContract(
                id = PermissionCapabilityId.AnswerPhoneCalls,
                kind = PermissionCapabilityKind.RuntimePermission,
                nameRes = R.string.protection_test_perm_name_answer_calls,
                grantedDetailRes = R.string.protection_test_perm_granted,
                degradedDetailRes = R.string.protection_test_perm_not_granted,
                degradedModeRes = R.string.permission_contract_degraded_answer_calls,
                recoveryHintRes = R.string.protection_test_fix_permissions,
                priority = PermissionCapabilityPriority.Recommended,
                manifestPermission = Manifest.permission.ANSWER_PHONE_CALLS,
                advisoryDetailRes = R.string.permission_contract_answer_calls_not_needed,
            ),
            PermissionCapabilityContract(
                id = PermissionCapabilityId.Overlay,
                kind = PermissionCapabilityKind.SpecialAccess,
                nameRes = R.string.protection_test_overlay_permission,
                grantedDetailRes = R.string.protection_test_overlay_pass,
                degradedDetailRes = R.string.protection_test_overlay_fail,
                degradedModeRes = R.string.permission_contract_degraded_overlay,
                recoveryHintRes = R.string.protection_test_fix_overlay,
                priority = PermissionCapabilityPriority.Recommended,
                manifestPermission = Manifest.permission.SYSTEM_ALERT_WINDOW,
            ),
            PermissionCapabilityContract(
                id = PermissionCapabilityId.NotificationAccess,
                kind = PermissionCapabilityKind.SpecialAccess,
                nameRes = R.string.protection_test_notification_access,
                grantedDetailRes = R.string.protection_test_notif_pass,
                degradedDetailRes = R.string.protection_test_notif_fail,
                degradedModeRes = R.string.permission_contract_degraded_notification_access,
                recoveryHintRes = R.string.protection_test_fix_notifications,
                priority = PermissionCapabilityPriority.Recommended,
            ),
            PermissionCapabilityContract(
                id = PermissionCapabilityId.PostNotifications,
                kind = PermissionCapabilityKind.RuntimePermission,
                nameRes = R.string.permission_contract_post_notifications_name,
                grantedDetailRes = R.string.protection_test_perm_granted,
                degradedDetailRes = R.string.permission_contract_post_notifications_denied,
                degradedModeRes = R.string.permission_contract_degraded_post_notifications,
                recoveryHintRes = R.string.protection_test_fix_notifications,
                priority = PermissionCapabilityPriority.Recommended,
                manifestPermission = Manifest.permission.POST_NOTIFICATIONS,
                readyWhenRuntimePermissionNotRequired = true,
                unsupportedDetailRes = R.string.permission_contract_post_notifications_not_required,
            ),
        )

    val protectionTestPermissions =
        permissionCapabilityContracts
            .mapNotNull { contract ->
                contract.manifestPermission?.let { permission -> contract.id.name to permission }
            }

    fun hasCorePermissions(context: Context): Boolean = missingPermissions(context, corePermissions).isEmpty()

    fun hasCallProtectionPermissions(
        context: Context,
    ): Boolean = missingPermissions(context, callProtectionPermissions).isEmpty()

    fun hasSmsProtectionPermissions(
        context: Context,
    ): Boolean = missingPermissions(context, smsProtectionPermissions).isEmpty()

    fun missingCorePermissions(context: Context): List<String> = missingPermissions(context, corePermissions)

    fun missingEnabledProtectionPermissions(
        context: Context,
        callsEnabled: Boolean,
        smsEnabled: Boolean,
    ): List<String> {
        val permissions =
            buildList {
                if (callsEnabled) addAll(callProtectionPermissions)
                if (smsEnabled) addAll(smsProtectionPermissions)
            }.distinct()

        return if (permissions.isEmpty()) {
            missingCorePermissions(context)
        } else {
            missingPermissions(context, permissions)
        }
    }

    fun canReadSmsInbox(context: Context): Boolean = isPermissionGranted(context, Manifest.permission.READ_SMS)

    fun hasNotificationPermission(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            isPermissionGranted(context, Manifest.permission.POST_NOTIFICATIONS)
        } else {
            // Below API 33 there is no runtime POST_NOTIFICATIONS grant, but the
            // user can still disable notifications in OS settings — in which case
            // blocked-call alerts silently never appear. Reflect that state so the
            // UI can surface it (and its enable-in-settings fallback stays live).
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }

    fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun hasCallScreeningRole(
        roleManager: RoleManager?,
    ): Boolean = roleManager?.isRoleHeld(RoleManager.ROLE_CALL_SCREENING) == true

    fun isCallScreeningRoleAvailable(
        roleManager: RoleManager?,
    ): Boolean = roleManager?.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) == true

    /** Call blocking is on, but another app has the screening role, so Android asks CallShield about no call. */
    fun callsUnscreened(
        context: Context,
        blockCalls: Boolean,
    ): Boolean {
        val roleManager = context.getSystemService(RoleManager::class.java)
        return blockCalls && isCallScreeningRoleAvailable(roleManager) && !hasCallScreeningRole(roleManager)
    }

    /** The opt-in role that lets CallShield hold an outgoing call before it rings. */
    fun hasCallRedirectionRole(
        roleManager: RoleManager?,
    ): Boolean = roleManager?.isRoleHeld(RoleManager.ROLE_CALL_REDIRECTION) == true

    fun isCallRedirectionRoleAvailable(
        roleManager: RoleManager?,
    ): Boolean = roleManager?.isRoleAvailable(RoleManager.ROLE_CALL_REDIRECTION) == true

    /**
     * Asks Android directly. The `enabled_notification_listeners` setting, which
     * NotificationManagerCompat reads, is written about a quarter of a second
     * after the change, so a check run from the listener's own connect or
     * disconnect callback read the state from before it.
     */
    fun hasNotificationListenerAccess(context: Context): Boolean =
        context
            .getSystemService(NotificationManager::class.java)
            ?.isNotificationListenerAccessGranted(ComponentName(context, RcsNotificationListener::class.java)) == true

    /** Whether Android holds code texts back here, so only notification access shows them in time. */
    fun codeTextsHeld(apiLevel: Int = Build.VERSION.SDK_INT): Boolean = apiLevel >= CODE_TEXTS_HELD_API

    /** What missing notification access stops: also the code warning where code texts are held back. */
    fun notificationAccessModeRes(textsHeld: Boolean = codeTextsHeld()): Int =
        if (textsHeld) {
            R.string.permission_contract_degraded_notification_access_codes
        } else {
            R.string.permission_contract_degraded_notification_access
        }

    /** CallShield's own notification access toggle where Android has one (API 30+), else the list of listeners. */
    fun notificationAccessIntent(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                ComponentName(context, RcsNotificationListener::class.java).flattenToString(),
            )
        } else {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        }

    fun permissionContractStates(
        context: Context,
        roleManager: RoleManager? = context.getSystemService(Context.ROLE_SERVICE) as? RoleManager,
        answerHangUpEnabled: Boolean = false,
        callTimeLimitEnabled: Boolean = false,
    ): List<PermissionCapabilityState> =
        evaluatePermissionContract(
            PermissionReadinessSnapshot(
                answerHangUpEnabled = answerHangUpEnabled,
                callTimeLimitEnabled = callTimeLimitEnabled,
                grantedPermissions =
                    permissionCapabilityContracts
                        .mapNotNull { contract -> contract.manifestPermission }
                        .filter { permission -> isPermissionGranted(context, permission) }
                        .toSet(),
                callScreeningRoleHeld = hasCallScreeningRole(roleManager),
                callScreeningRoleAvailable = isCallScreeningRoleAvailable(roleManager),
                overlayGranted = canDrawOverlays(context),
                notificationAccessGranted = hasNotificationListenerAccess(context),
                postNotificationsRuntimeRequired = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
                smsInterceptionAdvisory = Build.VERSION.SDK_INT >= SMS_BROADCAST_ORDERING_ADVISORY_API,
                codeTextsHeld = codeTextsHeld(),
            ),
        )

    fun evaluatePermissionContract(snapshot: PermissionReadinessSnapshot): List<PermissionCapabilityState> =
        permissionCapabilityContracts.map { contract ->
            val ready = isCapabilityReady(contract, snapshot)

            when {
                ready &&
                    contract.id == PermissionCapabilityId.ReceiveSms &&
                    snapshot.smsInterceptionAdvisory -> {
                    PermissionCapabilityState(
                        contract = contract,
                        status = PermissionCapabilityStatus.Advisory,
                        detailRes = contract.advisoryDetailRes,
                    )
                }

                ready -> {
                    PermissionCapabilityState(
                        contract = contract,
                        status = PermissionCapabilityStatus.Ready,
                        detailRes = readyDetailRes(contract, snapshot),
                    )
                }

                contract.id == PermissionCapabilityId.CallScreeningRole &&
                    !snapshot.callScreeningRoleAvailable -> {
                    PermissionCapabilityState(
                        contract = contract,
                        status = PermissionCapabilityStatus.Unsupported,
                        detailRes = contract.unsupportedDetailRes,
                        recoveryHintRes = R.string.permission_contract_fix_call_screening_unsupported,
                    )
                }

                else -> {
                    PermissionCapabilityState(
                        contract = contract,
                        status = PermissionCapabilityStatus.Degraded,
                        detailRes = contract.degradedDetailRes,
                        recoveryHintRes = contract.recoveryHintRes,
                        modeRes =
                            when {
                                contract.id == PermissionCapabilityId.AnswerPhoneCalls && !snapshot.answerHangUpEnabled -> {
                                    R.string.permission_contract_degraded_call_time_limit
                                }

                                contract.id == PermissionCapabilityId.NotificationAccess -> {
                                    notificationAccessModeRes(snapshot.codeTextsHeld)
                                }

                                else -> {
                                    contract.degradedModeRes
                                }
                            },
                    )
                }
            }
        }

    private fun isCapabilityReady(
        contract: PermissionCapabilityContract,
        snapshot: PermissionReadinessSnapshot,
    ): Boolean =
        when (contract.kind) {
            PermissionCapabilityKind.RuntimePermission -> {
                val notificationPermissionNotRequired =
                    contract.id == PermissionCapabilityId.PostNotifications &&
                        !snapshot.postNotificationsRuntimeRequired &&
                        contract.readyWhenRuntimePermissionNotRequired
                // Nothing answers or ends a call until one of those settings is on,
                // and each asks for the grant itself, so a missing grant is not a gap.
                val answerCallsNotRequired =
                    contract.id == PermissionCapabilityId.AnswerPhoneCalls &&
                        !snapshot.answerHangUpEnabled &&
                        !snapshot.callTimeLimitEnabled

                contract.manifestPermission in snapshot.grantedPermissions ||
                    notificationPermissionNotRequired ||
                    answerCallsNotRequired
            }

            PermissionCapabilityKind.AndroidRole -> {
                snapshot.callScreeningRoleAvailable && snapshot.callScreeningRoleHeld
            }

            PermissionCapabilityKind.SpecialAccess -> {
                when (contract.id) {
                    PermissionCapabilityId.Overlay -> snapshot.overlayGranted
                    PermissionCapabilityId.NotificationAccess -> snapshot.notificationAccessGranted
                    else -> false
                }
            }
        }

    private fun readyDetailRes(
        contract: PermissionCapabilityContract,
        snapshot: PermissionReadinessSnapshot,
    ): Int =
        if (
            contract.id == PermissionCapabilityId.PostNotifications &&
            !snapshot.postNotificationsRuntimeRequired
        ) {
            contract.unsupportedDetailRes
        } else if (
            contract.id == PermissionCapabilityId.AnswerPhoneCalls &&
            contract.manifestPermission !in snapshot.grantedPermissions
        ) {
            contract.advisoryDetailRes
        } else {
            contract.grantedDetailRes
        }

    /**
     * True when a contacts-dependent screening mode is enabled but
     * `READ_CONTACTS` is currently denied — a silent protection degradation.
     * Contacts-only mode and the contact-whitelist layer both resolve to "no
     * opinion" (null) when the permission is missing, so the user believes
     * contacts are trusted/gating while the layer is actually inert. The base
     * readiness matrix reports `READ_CONTACTS` as a generic degraded row but
     * does not tie it to the *enabled mode*; this predicate does.
     *
     * Pure (boolean-in, boolean-out) so it is unit-testable off-device; the
     * mode flags come from the caller's DataStore snapshot to avoid a
     * permissions→data layering dependency.
     */
    fun isContactsModeDegraded(
        contactWhitelistEnabled: Boolean,
        contactsOnlyEnabled: Boolean,
        readContactsGranted: Boolean,
    ): Boolean = (contactWhitelistEnabled || contactsOnlyEnabled) && !readContactsGranted

    /**
     * Live overload: reads the current `READ_CONTACTS` grant, with the enabled
     * mode flags supplied by the caller (they own the DataStore read).
     */
    fun isContactsModeDegraded(
        context: Context,
        contactWhitelistEnabled: Boolean,
        contactsOnlyEnabled: Boolean,
    ): Boolean =
        isContactsModeDegraded(
            contactWhitelistEnabled = contactWhitelistEnabled,
            contactsOnlyEnabled = contactsOnlyEnabled,
            readContactsGranted = isPermissionGranted(context, Manifest.permission.READ_CONTACTS),
        )

    fun isPermissionGranted(
        context: Context,
        permission: String,
    ): Boolean = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun missingPermissions(
        context: Context,
        permissions: List<String>,
    ): List<String> = permissions.filterNot { permission -> isPermissionGranted(context, permission) }
}
