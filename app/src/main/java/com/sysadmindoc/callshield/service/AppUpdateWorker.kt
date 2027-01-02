package com.sysadmindoc.callshield.service

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.sysadmindoc.callshield.BuildConfig
import com.sysadmindoc.callshield.data.AppUpdateRelease
import com.sysadmindoc.callshield.data.AppUpdateState
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.remote.GitHubDataSource
import com.sysadmindoc.callshield.data.remote.StrictOffline
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/** Checks the public release metadata only when the user opted into updates. */
@HiltWorker
class AppUpdateWorker
    @AssistedInject
    constructor(
        @Assisted context: Context,
        @Assisted params: WorkerParameters,
        private val repository: SpamRepository,
        private val github: GitHubDataSource,
    ) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            if (!repository.appUpdateChecksEnabled.first()) return Result.success()
            if (StrictOffline.blocksRequests()) return Result.success()

            val previous = repository.appUpdateState.first()
            val latest = github.fetchLatestRelease()
            val state =
                latest.fold(
                    onSuccess = { release -> AppUpdateState.fromRelease(BuildConfig.VERSION_NAME, release) },
                    onFailure = { previous.failed() },
                )
            repository.recordAppUpdateState(state)

            if (state.announcesAfter(previous)) {
                state.toRelease()?.let { NotificationHelper.notifyAppUpdate(applicationContext, it) }
            }
            // The weekly check tries again in a few hours. Someone who pressed Check now sees that it failed and can press it again.
            return if (latest.isFailure && PERIODIC_WORK_NAME in tags) Result.retry() else Result.success()
        }

        private fun AppUpdateState.toRelease(): AppUpdateRelease? =
            if (releaseUrl.isNullOrBlank() || latestTag.isNullOrBlank()) {
                null
            } else {
                AppUpdateRelease(latestTag, releaseUrl, checksumUrl)
            }

        companion object {
            internal const val PERIODIC_WORK_NAME = "callshield_app_update_check"
            private const val IMMEDIATE_WORK_NAME = "callshield_app_update_check_now"
            private const val CHECK_INTERVAL_DAYS = 7L

            // WorkManager's longest wait between tries.
            private const val RETRY_HOURS = 5L

            fun schedule(context: Context) {
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    PERIODIC_WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    periodicRequest(),
                )
            }

            /**
             * Schedules the weekly check when [isEnabled] says the user turned it on.
             * CallShieldApp calls this at startup on appScope, which has no exception
             * handler, so an error reading the setting or scheduling is logged and the
             * check waits for the next start instead of taking the process down.
             */
            suspend fun scheduleIfEnabled(
                context: Context,
                isEnabled: suspend () -> Boolean,
            ) {
                try {
                    if (isEnabled()) schedule(context)
                } catch (e: Exception) {
                    Log.w("AppUpdateWorker", "Failed to schedule the app update check", e)
                }
            }

            fun cancel(context: Context) {
                WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK_NAME)
            }

            fun checkNow(context: Context) {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    IMMEDIATE_WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    immediateRequest(),
                )
            }

            internal fun periodicRequest(): PeriodicWorkRequest =
                PeriodicWorkRequestBuilder<AppUpdateWorker>(CHECK_INTERVAL_DAYS, TimeUnit.DAYS)
                    .setInitialDelay(CHECK_INTERVAL_DAYS, TimeUnit.DAYS)
                    .setConstraints(networkConstraints())
                    .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_HOURS, TimeUnit.HOURS)
                    .addTag(PERIODIC_WORK_NAME)
                    .build()

            internal fun immediateRequest(): OneTimeWorkRequest =
                OneTimeWorkRequestBuilder<AppUpdateWorker>()
                    .setConstraints(networkConstraints())
                    .build()

            private fun networkConstraints(): Constraints =
                Constraints
                    .Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
        }
    }
