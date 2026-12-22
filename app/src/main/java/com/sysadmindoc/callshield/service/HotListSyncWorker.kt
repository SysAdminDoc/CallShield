package com.sysadmindoc.callshield.service

import android.content.Context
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
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.checker.CheckerDependencies
import com.sysadmindoc.callshield.data.local.SpamDao
import com.sysadmindoc.callshield.data.remote.HotFeedDataSource
import com.sysadmindoc.callshield.data.remote.StrictOffline
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/**
 * Syncs lightweight real-time data from GitHub every 30 minutes:
 *
 *  - hot_numbers.json  — top 500 numbers trending in community reports (last 24h)
 *  - hot_ranges.json   — NPA-NXX prefixes with 4+ hot numbers and 6+ reporters (active campaigns)
 *  - spam_domains.json — URL domains reported in SMS spam (phishing blocklist)
 *
 * Hot list numbers go into the Room database (source="hot_list") so they
 * participate in the normal isSpam() database-match layer.
 *
 * Hot ranges and spam domains are loaded directly into SpamHeuristics and
 * SmsContentAnalyzer in-memory — no database write needed since they're
 * refreshed every 30 min anyway.
 */
@HiltWorker
class HotListSyncWorker
    @AssistedInject
    constructor(
        @Assisted context: Context,
        @Assisted params: WorkerParameters,
        private val repo: SpamRepository,
        private val dao: SpamDao,
        private val hotFeedDataSource: HotFeedDataSource,
        private val checkerDependencies: CheckerDependencies,
    ) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            // Nothing goes out before setup is finished, where the person can choose
            // to stay offline. The bundled copy covers until then.
            if (!repo.onboardingDone.first()) return Result.success()
            // Strict offline mode: skip quietly. The next period checks again.
            if (StrictOffline.blocksRequests()) return Result.success()
            return try {
                val outcome =
                    HotDataSync.refresh(
                        context = applicationContext,
                        source = hotFeedDataSource,
                        repo = repo,
                        dao = dao,
                        dependencies = checkerDependencies,
                    )
                FeedTrustNotice.maybeNotify(applicationContext, repo)
                // Retry whenever nothing was actually refreshed from the remote
                // feeds. Existing on-device protection no longer counts as
                // success: the bundled snapshot is not used to repair a stale
                // store any more, so a failed fetch leaves genuinely stale data
                // that a backed-off retry should replace.
                if (outcome.refreshedAnyFeed && outcome.unavailableFeeds.isEmpty()) {
                    Result.success()
                } else {
                    retryOrWaitForNextRun()
                }
            } catch (_: Exception) {
                retryOrWaitForNextRun()
            }
        }

        // Linear backoff with no cap grew past the 30 minute period, so a feed
        // that stayed down slowed every refresh to one every few hours. A failed
        // result on periodic work just waits for the next period.
        private fun retryOrWaitForNextRun(): Result = if (runAttemptCount + 1 >= MAX_ATTEMPTS) Result.failure() else Result.retry()

        companion object {
            internal const val WORK_NAME = BackgroundWorkNames.HOT_LIST

            /** The first run and two backed-off retries, all inside one 30 minute period. */
            internal const val MAX_ATTEMPTS = 3

            fun schedule(context: Context) {
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    periodicRequest(),
                )
            }

            /**
             * One refresh as soon as there's a network, for when the trending
             * rows are known to be gone, such as after a damaged database was
             * rebuilt. The periodic run could be up to 30 minutes away.
             */
            fun syncNow(context: Context) {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    BackgroundWorkNames.HOT_LIST_NOW,
                    ExistingWorkPolicy.KEEP,
                    syncNowRequest(),
                )
            }

            internal fun syncNowRequest(): OneTimeWorkRequest =
                OneTimeWorkRequestBuilder<HotListSyncWorker>()
                    .setConstraints(networkConstraints())
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 5, TimeUnit.MINUTES)
                    .build()

            internal fun periodicRequest(): PeriodicWorkRequest =
                PeriodicWorkRequestBuilder<HotListSyncWorker>(30, TimeUnit.MINUTES)
                    .setConstraints(networkConstraints())
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 5, TimeUnit.MINUTES)
                    .build()

            private fun networkConstraints(): Constraints =
                Constraints
                    .Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
        }
    }
