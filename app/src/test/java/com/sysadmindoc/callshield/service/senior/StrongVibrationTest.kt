package com.sysadmindoc.callshield.service.senior

import com.sysadmindoc.callshield.data.VibrationPattern
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StrongVibrationTest {
    @Test
    fun `long pulses vibrate harder and longer than Android's default`() {
        val ring = StrongVibration.ring(VibrationPattern.LONG_PULSES)
        val cycle = ring.drop(StrongVibration.RING_REPEAT_FROM)

        // AOSP's default ring vibration is a second on, a second off.
        assertTrue(pulses(ring).sum() > cycle.sum() / 2)
        assertArrayEquals(longArrayOf(0, 800, 300, 800, 300, 1_200, 600), ring)
        assertArrayEquals(longArrayOf(0, 500, 250, 500, 250, 700), StrongVibration.reminder(VibrationPattern.LONG_PULSES))
    }

    @Test
    fun `quick taps come four at a time with a rest between groups`() {
        // #53
        val ring = StrongVibration.ring(VibrationPattern.QUICK_TAPS)

        assertEquals(listOf(70L, 70L, 70L, 70L), pulses(ring))
        assertEquals("inside the group, then the rest", listOf(0L, 80L, 80L, 80L, 600L), rests(ring))

        val reminder = StrongVibration.reminder(VibrationPattern.QUICK_TAPS)
        assertEquals("two groups", List(8) { 70L }, pulses(reminder))
        assertEquals(listOf(0L, 80L, 80L, 80L, 400L, 80L, 80L, 80L), rests(reminder))
    }

    @Test
    fun `SOS is three short, three long and three short`() {
        // #53
        val ring = StrongVibration.ring(VibrationPattern.SOS)

        assertEquals(listOf(200L, 200L, 200L, 600L, 600L, 600L, 200L, 200L, 200L), pulses(ring))
        assertEquals("letters stand apart, and the round rests before it repeats", listOf(0L, 150L, 150L, 350L, 200L, 200L, 350L, 150L, 150L, 1_200L), rests(ring))

        val reminder = StrongVibration.reminder(VibrationPattern.SOS)
        assertEquals(listOf(120L, 120L, 120L, 360L, 360L, 360L, 120L, 120L, 120L), pulses(reminder))
        assertTrue("the short form fits before the reminder's words", reminder.sum() < 3_000L)
    }

    @Test
    fun `every pattern is well formed for VibrationEffect`() {
        VibrationPattern.entries.forEach { pattern ->
            listOf(StrongVibration.ring(pattern), StrongVibration.reminder(pattern)).forEach { timings ->
                val amplitudes = StrongVibration.amplitudes(timings)
                assertEquals(timings.size, amplitudes.size)
                assertTrue("$pattern: a rest and a pulse by turns", amplitudes.withIndex().all { (at, value) -> value == if (at % 2 == 1) 255 else 0 })
                assertTrue("$pattern: ${timings.toList()}", timings.first() == 0L && timings.drop(1).all { it > 0 })
            }
            // A repeat that starts on a pulse keeps the rhythm with no dead first beat, and ends on a rest.
            val ring = StrongVibration.ring(pattern)
            assertEquals(1, StrongVibration.RING_REPEAT_FROM)
            assertEquals("$pattern ends on a rest", 1, ring.size % 2)
        }
    }

    private fun pulses(timings: LongArray) = timings.filterIndexed { at, _ -> at % 2 == 1 }

    private fun rests(timings: LongArray) = timings.filterIndexed { at, _ -> at % 2 == 0 }
}
