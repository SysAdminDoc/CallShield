package com.sysadmindoc.callshield.service.senior

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TorchBlinkerTest {
    private var now = 0L

    private inner class FakeScheduler : SeniorRingSession.Scheduler {
        val tasks = mutableListOf<Pair<Long, () -> Unit>>()

        override fun postDelayed(
            delayMillis: Long,
            task: () -> Unit,
        ) {
            tasks += (now + delayMillis) to task
        }

        override fun cancelAll() = tasks.clear()

        fun advance(millis: Long) {
            val until = now + millis
            while (true) {
                val next = tasks.filter { it.first <= until }.minByOrNull { it.first } ?: break
                tasks.remove(next)
                now = next.first
                next.second()
            }
            now = until
        }
    }

    /** Echoes every change back like CameraManager's callback does. */
    private class FakeTorch(
        var state: Boolean? = false,
        var refuse: Boolean = false,
    ) : TorchBlinker.Torch {
        var listener: ((Boolean?) -> Unit)? = null
        val sets = mutableListOf<Boolean>()

        override fun watch(onState: (Boolean?) -> Unit) {
            listener = onState
            onState(state)
        }

        override fun unwatch() {
            listener = null
        }

        override fun set(on: Boolean): Boolean {
            if (refuse) return false
            sets += on
            state = on
            listener?.invoke(on)
            return true
        }

        fun external(change: Boolean?) {
            state = change
            listener?.invoke(change)
        }
    }

    private val scheduler = FakeScheduler()

    @Test
    fun `it blinks once a second until stopped and leaves the light off`() {
        val torch = FakeTorch()
        val blinker = TorchBlinker(scheduler, torch)

        blinker.start()
        scheduler.advance(2_900)
        assertEquals(listOf(true, false, true, false, true, false), torch.sets)

        blinker.stop()
        assertEquals(false, torch.state)
        assertNull(torch.listener)
        assertTrue(scheduler.tasks.isEmpty())
    }

    @Test
    fun `stopping while lit turns the light off`() {
        val torch = FakeTorch()
        val blinker = TorchBlinker(scheduler, torch)
        blinker.start()
        assertEquals(true, torch.state)

        blinker.stop()

        assertEquals(false, torch.state)
    }

    @Test
    fun `a flashlight the user already has on is left alone`() {
        val torch = FakeTorch(state = true)
        val blinker = TorchBlinker(scheduler, torch)

        blinker.start()
        scheduler.advance(3_000)
        blinker.stop()

        assertEquals(emptyList<Boolean>(), torch.sets)
        assertEquals(true, torch.state)
    }

    @Test
    fun `another app opening the camera ends the blinking without touching the torch`() {
        val torch = FakeTorch()
        val blinker = TorchBlinker(scheduler, torch)
        blinker.start()
        scheduler.advance(700)
        val before = torch.sets.size

        torch.external(null)
        scheduler.advance(3_000)
        blinker.stop()

        assertEquals(before, torch.sets.size)
        assertNull(torch.listener)
    }

    @Test
    fun `the user turning the flashlight on mid-blink keeps it on`() {
        val torch = FakeTorch()
        val blinker = TorchBlinker(scheduler, torch)
        blinker.start()
        scheduler.advance(700)
        val before = torch.sets.size

        torch.external(true)
        scheduler.advance(3_000)
        blinker.stop()

        assertEquals(before, torch.sets.size)
        assertEquals(true, torch.state)
    }

    @Test
    fun `a camera that refuses the torch is let go`() {
        val torch = FakeTorch(refuse = true)
        val blinker = TorchBlinker(scheduler, torch)

        blinker.start()
        scheduler.advance(3_000)

        assertEquals(emptyList<Boolean>(), torch.sets)
        assertNull(torch.listener)
    }

    @Test
    fun `a reminder blinks three times and stops by itself`() {
        val torch = FakeTorch()
        val blinker = TorchBlinker(scheduler, torch, onMillis = 400, offMillis = 400, times = 3)

        blinker.start()
        scheduler.advance(10_000)

        assertEquals(listOf(true, false, true, false, true, false), torch.sets)
        assertFalse(torch.state ?: true)
        assertNull(torch.listener)
    }
}
