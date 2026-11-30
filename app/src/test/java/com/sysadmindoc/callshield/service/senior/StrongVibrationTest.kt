package com.sysadmindoc.callshield.service.senior

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StrongVibrationTest {
    @Test
    fun `the ring pattern vibrates harder and longer than Android's default`() {
        // AOSP's default ring vibration is a second on, a second off.
        assertTrue(StrongVibration.ringDutyCycle() > 0.5)
        assertTrue(StrongVibration.RING_AMPLITUDES.filter { it > 0 }.all { it == 255 })
    }

    @Test
    fun `the patterns are well formed for VibrationEffect`() {
        assertEquals(StrongVibration.RING_TIMINGS.size, StrongVibration.RING_AMPLITUDES.size)
        assertEquals(StrongVibration.REMINDER_TIMINGS.size, StrongVibration.REMINDER_AMPLITUDES.size)
        assertTrue(StrongVibration.RING_REPEAT_FROM in StrongVibration.RING_TIMINGS.indices)
        // A repeat that starts on a pulse keeps the rhythm with no dead first beat.
        assertTrue(StrongVibration.RING_AMPLITUDES[StrongVibration.RING_REPEAT_FROM] > 0)
        assertTrue(StrongVibration.RING_TIMINGS.all { it >= 0 })
    }
}
