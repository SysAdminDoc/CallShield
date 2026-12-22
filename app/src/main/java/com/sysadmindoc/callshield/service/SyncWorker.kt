package com.sysadmindoc.callshield.service

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.sysadmindoc.callshield.data.SpamMLScorer
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.remote.StrictOffline
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

@HiltWorker
class SyncWorker
    @AssistedInject
    constructor(
        @Assisted context: Context,
        @Assisted params: WorkerParameters,
        private val syncDatabase: SyncDatabaseUseCase,
        private val spamMLScorer: SpamMLScorer,
        private val repo: SpamRepository,
    ) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            // Nothing goes out before setup is finished, where the person can choose
            // to stay offline. Finishing setup starts the first sync itself.
            if (!repo.onboardingDone.first()) return Result.success()
            // Strict offline mode: no request, and a retry would only ask again. The
            // sync still runs, since an empty database gets the list that came with
            // the app without one. The next period checks again.
            if (StrictOffline.blocksRequests()) {
                syncDatabase()
                return Result.success()
            }
            val result = syncDatabase()

            // Also sync the ML model weights file — lightweight, same GitHub repo
            spamMLScorer.syncWeights(applicationContext)

            // And the signed release notice Home offers to older builds, and
            // the signed catalog of lists Settings offers.
            try {
                repo.refreshAppReleaseNotice()
                repo.refreshListCatalog()
            } catch (e: Exception) {
                android.util.Log.w("SyncWorker", "Release notice or list catalog refresh failed", e)
            }

            // A pin failure still reports success when older data is on the
            // device, so it is surfaced here rather than through the result.
            FeedTrustNotice.maybeNotify(applicationContext, repo)

            return when {
                result.success -> Result.success()
                result.shouldRetry -> Result.retry()
                else -> Result.failure() // permanent failure (e.g. HTTP 404) — don't mask as success
            }
        }

        companion object {
            internal const val WORK_NAME = BackgroundWorkNames.SYNC

            // UPDATE rather than KEEP, here and in every other periodic worker:
            // KEEP left an existing install on the interval and constraints it
            // was first scheduled with. UPDATE swaps the spec in place, keeps
            // the enqueue time and never interrupts a run in progress.
            fun schedule(context: Context) {
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    periodicRequest(),
                )
            }

            fun syncNow(context: Context) {
                WorkManager.getInstance(context).enqueue(syncNowRequest())
            }

            internal fun periodicRequest(): PeriodicWorkRequest =
                PeriodicWorkRequestBuilder<SyncWorker>(6, TimeUnit.HOURS)
                    .setConstraints(networkConstraints())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                    .build()

            internal fun syncNowRequest(): OneTimeWorkRequest =
                OneTimeWorkRequestBuilder<SyncWorker>()
                    .setConstraints(networkConstraints())
                    .build()

            private fun networkConstraints(): Constraints =
                Constraints
                    .Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
        }
    }
