package com.sysadmindoc.callshield.service.senior

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** #60: the call volume put back up when it drops under a level mid-call. */
class CallVolumeFloorTest {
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

    private class FakeAudio(
        var calling: Boolean = true,
        var fixed: Boolean = false,
        var level: Int = 2,
        val max: Int = 10,
    ) : CallVolumeFloor.Audio {
        val writes = mutableListOf<Int>()

        override fun inCall() = calling

        override fun volumeFixed() = fixed

        override fun volume() = level

        override fun maxVolume() = max

        override fun setVolume(index: Int) {
            level = index
            writes += index
        }
    }

    private val scheduler = FakeScheduler()
    private val audio = FakeAudio()

    @Test
    fun `a call volume under the level goes up to it and back up after each drop`() {
        val floor = CallVolumeFloor(scheduler, audio, percent = 70)
        floor.start()
        assertEquals(7, audio.level)

        // A cheek on the side key mid-call.
        audio.level = 3
        scheduler.advance(CallVolumeFloor.CHECK_MS)
        assertEquals(7, audio.level)
    }

    @Test
    fun `a call volume at or above the level is left where the person put it`() {
        audio.level = 9
        val floor = CallVolumeFloor(scheduler, audio, percent = 70)
        floor.start()
        audio.level = 8
        scheduler.advance(5 * CallVolumeFloor.CHECK_MS)

        assertEquals(emptyList<Int>(), audio.writes)
        assertEquals(8, audio.level)
    }

    @Test
    fun `it stops by itself once the call ends`() {
        val floor = CallVolumeFloor(scheduler, audio, percent = 70)
        floor.start()
        audio.calling = false
        scheduler.advance(CallVolumeFloor.CHECK_MS)
        val writes = audio.writes.size

        audio.calling = true
        audio.level = 1
        scheduler.advance(10 * CallVolumeFloor.CHECK_MS)

        assertTrue(floor.isStopped)
        assertEquals(writes, audio.writes.size)
        assertTrue(scheduler.tasks.isEmpty())
    }

    @Test
    fun `a phone with fixed volume is left alone`() {
        audio.fixed = true
        val floor = CallVolumeFloor(scheduler, audio, percent = 70)
        floor.start()

        assertEquals(emptyList<Int>(), audio.writes)
        assertTrue(floor.isStopped)
    }
}
