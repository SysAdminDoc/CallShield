package com.sysadmindoc.callshield.service

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkerParameters
import java.io.IOException

/** Looks for a remote-control app that arrived while [RemoteControlAppWarning] couldn't listen, until the call no longer counts. */
class RemoteControlAppCheckWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        try {
            // Appended, so the next look starts once this run has finished.
            RemoteControlAppWarning.look(applicationContext)?.let {
                RemoteControlAppWarning.schedule(applicationContext, it, ExistingWorkPolicy.APPEND_OR_REPLACE)
            }
            Result.success()
        } catch (e: IOException) {
            Log.w("RemoteControlAppCheck", "Couldn't look for remote-control apps", e)
            retryOrGiveUp(runAttemptCount)
        }

    companion object {
        /**
         * WorkManager's default backoff puts the last try about 15 minutes
         * after the first failure, past the 10 minutes after a call that this
         * watches. The call's end looks again anyway.
         */
        internal const val MAX_ATTEMPTS = 6

        internal fun retryOrGiveUp(runAttemptCount: Int): Result = if (runAttemptCount + 1 >= MAX_ATTEMPTS) Result.failure() else Result.retry()
    }
}
