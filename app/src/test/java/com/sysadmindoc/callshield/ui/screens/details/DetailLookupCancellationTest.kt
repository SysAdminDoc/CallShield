package com.sysadmindoc.callshield.ui.screens.details

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The number page's Check sources lookup caught every exception, the
 * cancellation of a page left mid-lookup included, and went on to show
 * "couldn't check" on a page that was gone.
 */
class DetailLookupCancellationTest {
    @Test
    fun `leaving the page mid-lookup cancels it, and only a real failure reads as one`() =
        runBlocking {
            assertNull(lookupIoOrNull<Int> { error("offline") })

            var failureShown = false
            val started = CompletableDeferred<Unit>()
            val lookup =
                launch {
                    val result =
                        lookupIoOrNull<Int> {
                            started.complete(Unit)
                            awaitCancellation()
                        }
                    if (result == null) failureShown = true
                }
            started.await()
            lookup.cancelAndJoin()

            assertTrue(lookup.isCancelled)
            assertFalse(failureShown)
        }
}
