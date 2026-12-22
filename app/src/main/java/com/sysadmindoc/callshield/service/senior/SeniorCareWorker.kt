package com.sysadmindoc.callshield.service.senior

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.sysadmindoc.callshield.data.NightHours
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * The ringer floor's cheap periodic check: every 15 minutes (WorkManager's
 * shortest period), the ring and notification volumes go back up to the
 * floor if they've dropped below it. Rings and reminders check it too.
 */
class SeniorCareWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        try {
            val settings = SeniorCare.settings(applicationContext, fresh = true)
            if (settings.keepRingerAudible) {
                RingerFloor.apply(applicationContext, settings.ringerFloorPercent, settings.nightCapAt(NightHours.now()))
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Nothing escapes a periodic worker: a throw would end it for good.
            Log.w("SeniorCareWorker", "Ringer floor check failed", e)
            Result.success()
        }

    companion object {
        private const val WORK_NAME = "senior_care_ringer_floor"
        private const val PERIOD_MINUTES = 15L

        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<SeniorCareWorker>(PERIOD_MINUTES, TimeUnit.MINUTES).build(),
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }
}
