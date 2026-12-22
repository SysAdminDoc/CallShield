package com.sysadmindoc.callshield.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NightHoursTest {
    private fun at(
        hour: Int,
        minute: Int = 0,
    ) = hour * 60 + minute

    @Test
    fun `hours that run over midnight cover both sides of it`() {
        val start = at(22)
        val end = at(7)

        listOf(at(22), at(23, 59), at(0), at(3, 30), at(6, 59)).forEach { assertTrue("$it", NightHours.covers(it, start, end)) }
        listOf(at(7), at(12), at(21, 59)).forEach { assertFalse("$it", NightHours.covers(it, start, end)) }
    }

    @Test
    fun `hours inside one day cover only those`() {
        val start = at(13)
        val end = at(15, 30)

        listOf(at(13), at(15, 29)).forEach { assertTrue("$it", NightHours.covers(it, start, end)) }
        listOf(at(0), at(12, 59), at(15, 30), at(23)).forEach { assertFalse("$it", NightHours.covers(it, start, end)) }
    }

    @Test
    fun `the same start and end cover the whole day`() {
        listOf(0, at(9), at(23, 59)).forEach { assertTrue("$it", NightHours.covers(it, at(9), at(9))) }
    }

    @Test
    fun `the cap counts only with both switches on and inside the hours`() {
        val on = SeniorCareSettings(enabled = true, softerAtNight = true)

        assertEquals("10 PM to 7 AM to start with", 40, on.nightCapAt(at(22)))
        assertEquals(40, on.nightCapAt(at(6, 59)))
        assertEquals(null, on.nightCapAt(at(7)))
        assertEquals(null, on.copy(enabled = false).nightCapAt(at(23)))
        assertEquals(null, on.copy(softerAtNight = false).nightCapAt(at(23)))
    }
}
