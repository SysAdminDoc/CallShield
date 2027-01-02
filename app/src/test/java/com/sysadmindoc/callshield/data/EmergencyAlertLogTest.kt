package com.sysadmindoc.callshield.data

import com.sysadmindoc.callshield.data.EmergencyAlertLog.Arrival
import com.sysadmindoc.callshield.data.EmergencyAlertLog.Level
import com.sysadmindoc.callshield.data.EmergencyAlertLog.Moment
import com.sysadmindoc.callshield.data.EmergencyAlertText.Danger
import org.junit.Assert.assertEquals
import org.junit.Test

/** What's on after a run of texts (#81). Minutes count from the first one. */
class EmergencyAlertLogTest {
    private class Sent(
        val minute: Int,
        val body: String,
        val from: String = "RSCHS",
    )

    private fun at(minute: Int) = Moment(wall = START + minute * MINUTE, elapsed = UPTIME + minute * MINUTE, boot = 7)

    private fun log(vararg texts: Sent) = texts.fold(EmergencyAlertLog()) { log, text -> log.after(Arrival(text.from, text.body, at(text.minute).wall, at(text.minute))) }

    private fun EmergencyAlertLog.shows(
        minute: Int,
        level: Level,
        danger: Danger? = null,
        others: List<Danger> = emptyList(),
    ) {
        val view = view(at(minute))
        assertEquals(Triple(level, danger, others), Triple(view.level, view.alert?.danger, view.others))
    }

    @Test
    fun `an alert is on until its own cancel, which shows for an hour`() {
        val log = log(Sent(0, DRONE), Sent(1, DRONE), Sent(2, DRONE, from = "MCHS"), Sent(30, DRONE_OFF))

        log(Sent(0, DRONE)).shows(29, Level.CAUTION, Danger.DRONE)
        log.shows(31, Level.CALLED_OFF, Danger.DRONE)
        log.shows(91, Level.NONE)
    }

    @Test
    fun `the worst danger shows first, and its end leaves the other one on`() {
        val both = log(Sent(0, DRONE), Sent(1, MISSILE))

        both.shows(2, Level.TAKE_COVER, Danger.MISSILE, listOf(Danger.DRONE))
        log(Sent(0, DRONE), Sent(1, MISSILE), Sent(30, MISSILE_OFF)).shows(31, Level.CAUTION, Danger.DRONE)
    }

    @Test
    fun `nobody but an emergency sender ends an official alert`() {
        log(Sent(0, MISSILE), Sent(5, MISSILE_OFF, from = "+79990001122")).shows(6, Level.TAKE_COVER, Danger.MISSILE)
        // The same name with a Cyrillic letter in it.
        log(Sent(0, MISSILE), Sent(5, MISSILE_OFF, from = "RS" + Char(0x421) + "HS")).shows(6, Level.TAKE_COVER, Danger.MISSILE)
        // A region's own sender ends what it started.
        log(Sent(0, MISSILE, from = "KURSK"), Sent(5, MISSILE_OFF, from = "KURSK")).shows(6, Level.CALLED_OFF, Danger.MISSILE)
    }

    @Test
    fun `without a clear cancel it turns into not confirmed, never into nothing`() {
        log(Sent(0, MISSILE)).shows(6 * 60, Level.NOT_CONFIRMED, Danger.MISSILE)
        log(Sent(0, MISSILE)).shows(24 * 60, Level.NONE)
        log(Sent(0, MISSILE), Sent(5, "Отбой тревоги")).shows(6, Level.NOT_CONFIRMED, Danger.MISSILE)
        log(Sent(0, MISSILE), Sent(5, "Отмена ракетной опасности в Суджанском районе")).shows(6, Level.NOT_CONFIRMED, Danger.MISSILE)
        log(Sent(0, MISSILE), Sent(5, "Отмена ракетной опасности в Белгородской области")).shows(6, Level.TAKE_COVER, Danger.MISSILE)
    }

    @Test
    fun `texts that arrive out of order are read by when they were sent`() {
        val late = Arrival("RSCHS", DRONE, sentAt = at(0).wall, now = at(12))

        log(Sent(10, DRONE_OFF)).after(late).shows(13, Level.CALLED_OFF, Danger.DRONE)
        log(Sent(10, DRONE_OFF), Sent(20, DRONE)).shows(21, Level.CAUTION, Danger.DRONE)
    }

    @Test
    fun `setting the phone's clock ahead doesn't age an alert`() {
        val dayAhead = at(5).copy(wall = at(5).wall + 24 * 60 * MINUTE)

        assertEquals(Level.TAKE_COVER, log(Sent(0, MISSILE)).view(dayAhead).level)
        // After a restart only the wall clock can tell.
        assertEquals(Level.NOT_CONFIRMED, log(Sent(0, MISSILE)).view(Moment(at(7 * 60).wall, elapsed = MINUTE, boot = 8)).level)
    }

    private companion object {
        const val MINUTE = 60_000L
        const val START = 1_800_000_000_000L
        const val UPTIME = 5_000_000L
        const val DRONE = "БЕСПИЛОТНАЯ ОПАСНОСТЬ в Курской области. Тел. 112"
        const val DRONE_OFF = "Отмена БЕСПИЛОТНОЙ ОПАСНОСТИ в Курской области. Тел. 112"
        const val MISSILE = "РАКЕТНАЯ ОПАСНОСТЬ в Курской области. Тел. 112"
        const val MISSILE_OFF = "Отбой ракетной опасности! Тел. 112"
    }
}
