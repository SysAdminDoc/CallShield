package com.sysadmindoc.callshield.service

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class RepeatedScreeningTest {
    private var now = 1_000L
    private val repeats = RepeatedScreening<String>(clock = { now })
    private val answers = mutableListOf<String>()

    @Test
    fun `a repeat that comes early waits for the first answer`() {
        assertFalse(repeats.joins("call") { answers += "first $it" })
        assertTrue(repeats.joins("call") { answers += "second $it" })
        assertTrue(repeats.joins("call") { answers += "third $it" })
        assertEquals(emptyList<String>(), answers)

        repeats.answered("call", "block")

        assertEquals(listOf("second block", "third block"), answers)
    }

    @Test
    fun `a repeat that comes late gets the same answer at once`() {
        assertFalse(repeats.joins("call") { answers += it })
        repeats.answered("call", "block")

        assertTrue(repeats.joins("call") { answers += it })

        assertEquals(listOf("block"), answers)
    }

    @Test
    fun `other calls and calls that can't be told apart are screened`() {
        assertFalse(repeats.joins("call") { answers += it })
        repeats.answered("call", "block")

        assertFalse(repeats.joins("another call") { answers += it })
        assertFalse(repeats.joins(null) { answers += it })
        repeats.answered(null, "block")
        assertFalse(repeats.joins(null) { answers += it })
        assertEquals(emptyList<String>(), answers)
    }

    @Test
    fun `an answer is remembered for a short time only`() {
        assertFalse(repeats.joins("call") { answers += it })
        repeats.answered("call", "block")

        now += RepeatedScreening.REMEMBER_MS
        assertTrue(repeats.joins("call") { answers += it })
        now += 1L
        assertFalse(repeats.joins("call") { answers += it })
    }

    @Test
    fun `a repeat Telecom gave up on doesn't stop the others`() {
        assertFalse(repeats.joins("call") { answers += "first $it" })
        repeats.joins("call") { error("the binding is gone") }
        repeats.joins("call") { answers += "third $it" }

        repeats.answered("call", "allow")

        assertEquals(listOf("third allow"), answers)
    }

    @Test
    fun `asks on many threads get one check and an answer each`() {
        val answered = AtomicInteger()
        val checks = AtomicInteger()
        val workers = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val finished = CountDownLatch(32)
        try {
            repeat(32) {
                workers.execute {
                    start.await()
                    if (!repeats.joins("call") { answered.incrementAndGet() }) {
                        checks.incrementAndGet()
                        repeats.answered("call", "block")
                    }
                    finished.countDown()
                }
            }
            start.countDown()
            assertTrue(finished.await(5, TimeUnit.SECONDS))
        } finally {
            workers.shutdownNow()
        }

        assertEquals(1, checks.get())
        assertEquals(31, answered.get())
    }
}
