package com.sysadmindoc.callshield.service

import androidx.work.ListenableWorker
import androidx.work.WorkRequest
import com.sysadmindoc.callshield.data.UnknownCallWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Both workers used to retry every IOException for good; their neighbours stop at MAX_ATTEMPTS. */
class WorkerRetryCapTest {
    @Test
    fun `the remote-control check gives up once the window it watches has passed`() {
        val max = RemoteControlAppCheckWorker.MAX_ATTEMPTS
        assertEquals(ListenableWorker.Result.retry(), RemoteControlAppCheckWorker.retryOrGiveUp(max - 2))
        assertEquals(ListenableWorker.Result.failure(), RemoteControlAppCheckWorker.retryOrGiveUp(max - 1))
        // WorkManager's default backoff: 30 seconds, doubling after each failure.
        val lastTryAfter = (0 until max - 1).sumOf { WorkRequest.DEFAULT_BACKOFF_DELAY_MILLIS shl it }
        assertTrue(lastTryAfter > UnknownCallWindow.AFTER_CALL_MS)
    }

    @Test
    fun `the protection hold keeps trying, since nothing else applies what the user asked for`() {
        assertEquals(ListenableWorker.Result.retry(), ProtectionHoldWorker.afterFailure())
    }
}
