package com.sysadmindoc.callshield.service

import android.app.role.RoleManager
import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.ui.widget.CallShieldWidget
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

internal data class ProtectionHealthSnapshot(
    val onboardingDone: Boolean,
    val callBlockingEnabled: Boolean,
    val callScreeningRoleAvailable: Boolean,
    val callScreeningRoleHeld: Boolean,
    val callScreeningRoleEverHeld: Boolean = true,
    val lossNoticeShown: Boolean,
)

internal enum class ProtectionHealthAction {
    NONE,
    NOTIFY_ROLE_LOST,
    CLEAR_ROLE_LOSS_NOTICE,
}

/** Whether Android still lets CallShield read notifications, and whether anything that's on needs it. */
internal data class ListenerHealthSnapshot(
    val features: ListenerFeatures,
    val accessGranted: Boolean,
    val accessEverGranted: Boolean,
    val lossNoticeShown: Boolean,
)

internal enum class ListenerHealthAction {
    NONE,
    NOTIFY_ACCESS_LOST,
    CLEAR_ACCESS_LOSS_NOTICE,
}

internal fun evaluateListenerHealth(snapshot: ListenerHealthSnapshot): ListenerHealthAction {
    val missing = snapshot.features.missAccess(snapshot.accessGranted, snapshot.accessEverGranted)
    return when {
        missing && !snapshot.lossNoticeShown -> ListenerHealthAction.NOTIFY_ACCESS_LOST
        !missing && snapshot.lossNoticeShown -> ListenerHealthAction.CLEAR_ACCESS_LOSS_NOTICE
        else -> ListenerHealthAction.NONE
    }
}

/**
 * What to do about emergency buttons on the lock screen that can't call by
 * themselves: true posts the notice, false takes it back, null leaves things be.
 */
internal fun lockScreenCallNotice(
    buttonsShown: Boolean,
    canCall: Boolean,
    noticeShown: Boolean,
): Boolean? {
    val broken = buttonsShown && !canCall
    return if (broken == noticeShown) null else broken
}

internal fun evaluateProtectionHealth(snapshot: ProtectionHealthSnapshot): ProtectionHealthAction {
    val shouldProtectCalls =
        snapshot.onboardingDone &&
            snapshot.callBlockingEnabled &&
            snapshot.callScreeningRoleAvailable

    return when {
        !shouldProtectCalls && snapshot.lossNoticeShown -> ProtectionHealthAction.CLEAR_ROLE_LOSS_NOTICE

        !shouldProtectCalls -> ProtectionHealthAction.NONE

        snapshot.callScreeningRoleHeld && snapshot.lossNoticeShown -> ProtectionHealthAction.CLEAR_ROLE_LOSS_NOTICE

        snapshot.callScreeningRoleHeld -> ProtectionHealthAction.NONE

        snapshot.lossNoticeShown -> ProtectionHealthAction.NONE

        // Never notify an install that never held the role ("Continue anyway"
        // onboarding path) — the alert's copy claims Android *stopped* routing
        // calls through CallShield, which would be false and reads as a nag.
        !snapshot.callScreeningRoleEverHeld -> ProtectionHealthAction.NONE

        else -> ProtectionHealthAction.NOTIFY_ROLE_LOST
    }
}

/**
 * Periodically verifies that Android is still routing incoming calls through
 * CallShield, that the features that read notifications still can, and that
 * the emergency buttons on the lock screen may still call.
 */
@HiltWorker
class ProtectionHealthWorker
    @AssistedInject
    constructor(
        @Assisted context: Context,
        @Assisted params: WorkerParameters,
        private val repository: SpamRepository,
    ) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            // Android doesn't say when another app takes the role, and the widget shows it.
            CallShieldWidget.refreshAll(applicationContext)?.join()
            val roleManager = applicationContext.getSystemService(Context.ROLE_SERVICE) as? RoleManager
            val noticeShown = repository.protectionRoleLossNoticeShown.first()
            val roleHeld = CallShieldPermissions.hasCallScreeningRole(roleManager)
            val everHeldStored = repository.protectionRoleEverHeld.first()
            val everHeld = everHeldStored || roleHeld
            if (roleHeld && !everHeldStored) repository.setProtectionRoleEverHeld()
            val action =
                evaluateProtectionHealth(
                    ProtectionHealthSnapshot(
                        onboardingDone = repository.onboardingDone.first(),
                        callBlockingEnabled = repository.blockCallsEnabled.first(),
                        callScreeningRoleAvailable = CallShieldPermissions.isCallScreeningRoleAvailable(roleManager),
                        callScreeningRoleHeld = roleHeld,
                        callScreeningRoleEverHeld = everHeld,
                        lossNoticeShown = noticeShown,
                    ),
                )

            checkListener()
            checkLockScreenCall()
            when (action) {
                ProtectionHealthAction.NONE -> {
                    Unit
                }

                ProtectionHealthAction.CLEAR_ROLE_LOSS_NOTICE -> {
                    repository.setProtectionRoleLossNoticeShown(false)
                    NotificationHelper.dismissCallScreeningRoleLost(applicationContext)
                }

                ProtectionHealthAction.NOTIFY_ROLE_LOST -> {
                    if (NotificationHelper.notifyCallScreeningRoleLost(applicationContext)) {
                        repository.setProtectionRoleLossNoticeShown(true)
                    }
                }
            }
            return Result.success()
        }

        private suspend fun checkListener() {
            val granted = CallShieldPermissions.hasNotificationListenerAccess(applicationContext)
            val everGranted = repository.listenerAccessEverGranted.first()
            if (granted && !everGranted) repository.setListenerAccessEverGranted()
            val action =
                evaluateListenerHealth(
                    ListenerHealthSnapshot(
                        features = listenerFeatures(),
                        accessGranted = granted,
                        accessEverGranted = granted || everGranted,
                        lossNoticeShown = repository.listenerLossNoticeShown.first(),
                    ),
                )
            when (action) {
                ListenerHealthAction.NONE -> {
                    Unit
                }

                ListenerHealthAction.CLEAR_ACCESS_LOSS_NOTICE -> {
                    repository.setListenerLossNoticeShown(false)
                    NotificationHelper.dismissNotificationAccessLost(applicationContext)
                }

                ListenerHealthAction.NOTIFY_ACCESS_LOST -> {
                    if (NotificationHelper.notifyNotificationAccessLost(applicationContext)) {
                        repository.setListenerLossNoticeShown(true)
                    }
                }
            }
        }

        /** A restore turns the buttons on without the permission, and Android takes it back from an app left unused. */
        private suspend fun checkLockScreenCall() {
            val notice =
                lockScreenCallNotice(
                    buttonsShown = repository.lockScreenCall.first().active,
                    canCall = CallPlacer.canPlace(applicationContext),
                    noticeShown = repository.lockScreenCallNoticeShown.first(),
                )
            when (notice) {
                true -> {
                    if (NotificationHelper.notifyLockScreenCallBroken(applicationContext)) repository.setLockScreenCallNoticeShown(true)
                }

                false -> {
                    repository.setLockScreenCallNoticeShown(false)
                    NotificationHelper.dismissLockScreenCallBroken(applicationContext)
                }

                null -> {
                    Unit
                }
            }
        }

        private suspend fun listenerFeatures() =
            ListenerFeatures(
                messageFilter =
                    ListenerFeatures.messageFilter(
                        filterOn = repository.rcsFilterEnabled.first(),
                        blockSms = repository.blockSmsEnabled.first(),
                        codeTextsHeld = CallShieldPermissions.codeTextsHeld(),
                    ),
                pushAlerts = repository.pushAlertEnabled.first(),
                meetingMode =
                    ListenerFeatures.meetingReadsNotifications(
                        on = repository.meetingModeEnabled.first(),
                        apps = repository.meetingModeApps.first(),
                        calendar = repository.meetingModeCalendar.first(),
                    ),
                hideCodes = repository.hideCodesDuringCalls.first(),
                callerNames = repository.cnapBlockPatterns.first().isNotEmpty(),
            )

        companion object {
            private const val PERIODIC_WORK_NAME = BackgroundWorkNames.PROTECTION_HEALTH
            private const val IMMEDIATE_WORK_NAME = "callshield_protection_health_now"

            // A Family Link change can take the role away at any hour, and a day unscreened is too long.
            private const val CHECK_INTERVAL_HOURS = 6L

            fun schedule(context: Context) {
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    PERIODIC_WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    periodicRequest(),
                )
            }

            fun checkNow(context: Context) {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    IMMEDIATE_WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    immediateRequest(),
                )
            }

            internal fun periodicRequest(): PeriodicWorkRequest =
                PeriodicWorkRequestBuilder<ProtectionHealthWorker>(CHECK_INTERVAL_HOURS, TimeUnit.HOURS)
                    .setInitialDelay(CHECK_INTERVAL_HOURS, TimeUnit.HOURS)
                    .build()

            internal fun immediateRequest(): OneTimeWorkRequest = OneTimeWorkRequestBuilder<ProtectionHealthWorker>().build()
        }
    }
