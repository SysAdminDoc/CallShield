package com.sysadmindoc.callshield.service

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkerParameters
import java.io.IOException

/**
 * Applies the changes [ProtectionHold] kept waiting once the call no longer
 * counts, and looks again while it does.
 *
 * Unlike the other workers it has no MAX_ATTEMPTS. What waits is a change the
 * user asked for, and nothing else applies it until another call ends, so
 * giving up would leave protection on while the screen still says it's
 * waiting. WorkManager's backoff stops growing at five hours, so a store that
 * keeps failing costs one try every five hours at most.
 */
class ProtectionHoldWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        try {
            // Appended, so the next look starts once this run has finished.
            ProtectionHold.releaseDue(applicationContext)?.let {
                ProtectionHold.schedule(applicationContext, it, ExistingWorkPolicy.APPEND_OR_REPLACE)
            }
            Result.success()
        } catch (e: IOException) {
            Log.w("ProtectionHoldWorker", "Couldn't apply the held changes", e)
            afterFailure()
        }

    companion object {
        /** Another try, however many came before: see the class note. */
        internal fun afterFailure(): Result = Result.retry()
    }
}
