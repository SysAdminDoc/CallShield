package com.sysadmindoc.callshield.data.checker

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MeetingModeCheckerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val zoom = "us.zoom.videomeetings"
    private val teams = "com.microsoft.teams"

    private val zoomPicked =
        preferencesOf(
            SpamRepository.KEY_MEETING_MODE to true,
            SpamRepository.KEY_MEETING_MODE_APPS to setOf(zoom),
        )

    private fun checker(
        inMeeting: Set<String>,
        contacts: Set<String> = emptySet(),
        calendarBusy: suspend () -> Boolean = { error("the calendar switch is off") },
    ) = MeetingModeChecker(
        appContext = context,
        spamHeuristics = SpamHeuristics(),
        activeMeetingApps = { inMeeting },
        inCalendarEvent = { calendarBusy() },
        isContact = { _, number -> number in contacts },
    )

    private fun ctx(
        prefs: Preferences,
        number: String = "+12125550123",
        realtimeCall: Boolean = true,
        smsBody: String? = null,
    ) = CheckContext(appContext = context, number = number, realtimeCall = realtimeCall, prefs = prefs, smsBody = smsBody)

    @Test
    fun `silences an unknown caller while a picked app is in a meeting`() =
        runBlocking {
            val result = checker(inMeeting = setOf(zoom)).check(ctx(zoomPicked))

            assertEquals(true, result?.shouldBlock)
            assertEquals(MeetingModeChecker.MATCH_SOURCE, result?.matchSource)
            assertEquals(BlockReasonCode.MEETING_MODE, result?.reasonCode)
            assertEquals("Zoom", result?.description)
        }

    @Test
    fun `a meeting in an app the user didn't pick changes nothing`() =
        runBlocking {
            assertNull(checker(inMeeting = setOf(teams)).check(ctx(zoomPicked)))
        }

    @Test
    fun `no meeting in progress lets the call ring`() =
        runBlocking {
            assertNull(checker(inMeeting = emptySet()).check(ctx(zoomPicked)))
        }

    @Test
    fun `contacts always ring during a meeting`() =
        runBlocking {
            val contact = "+12125550123"
            assertNull(checker(inMeeting = setOf(zoom), contacts = setOf(contact)).check(ctx(zoomPicked, number = contact)))
        }

    @Test
    fun `only live calls with the setting on and an app picked are checked`() =
        runBlocking {
            val checker = checker(inMeeting = setOf(zoom))
            assertTrue(checker.isEnabled(ctx(zoomPicked)))
            assertFalse(checker.isEnabled(ctx(zoomPicked, realtimeCall = false)))
            assertFalse(checker.isEnabled(ctx(zoomPicked, smsBody = "hello")))
            assertFalse(
                checker.isEnabled(
                    ctx(
                        preferencesOf(
                            SpamRepository.KEY_MEETING_MODE to false,
                            SpamRepository.KEY_MEETING_MODE_APPS to setOf(zoom),
                        ),
                    ),
                ),
            )
            assertFalse(checker.isEnabled(ctx(preferencesOf(SpamRepository.KEY_MEETING_MODE to true))))
        }

    private val calendarOn =
        preferencesOf(
            SpamRepository.KEY_MEETING_MODE to true,
            SpamRepository.KEY_MEETING_MODE_CALENDAR to true,
        )

    @Test
    fun `a calendar event silences an unknown caller with no app picked`() =
        runBlocking {
            val busy = checker(inMeeting = emptySet(), calendarBusy = { true })
            assertTrue(busy.isEnabled(ctx(calendarOn)))
            val result = busy.check(ctx(calendarOn))
            assertEquals(BlockReasonCode.MEETING_MODE, result?.reasonCode)
            assertEquals("Calendar event", result?.description)

            assertNull(checker(inMeeting = emptySet(), calendarBusy = { false }).check(ctx(calendarOn)))
            assertFalse(busy.isEnabled(ctx(preferencesOf(SpamRepository.KEY_MEETING_MODE_CALENDAR to true))))
        }

    @Test
    fun `a contact or a meeting app already answers without reading the calendar`() =
        runBlocking {
            val contact = "+12125550123"
            assertNull(checker(inMeeting = emptySet(), contacts = setOf(contact)).check(ctx(calendarOn, number = contact)))

            val both = calendarOn.toMutablePreferences().apply { set(SpamRepository.KEY_MEETING_MODE_APPS, setOf(zoom)) }
            assertEquals("Zoom", checker(inMeeting = setOf(zoom)).check(ctx(both))?.description)
        }

    @Test
    fun `an allow above it wins in the pipeline`() =
        runBlocking {
            val allow =
                object : IChecker {
                    override val priority = CheckerPriority.PUSH_ALERT_BRIDGE
                    override val name = "push_alert"

                    override suspend fun check(ctx: CheckContext) = BlockResult.allow("push_alert")
                }
            val chain = listOf(allow, checker(inMeeting = setOf(zoom))).sortedByDescending { it.priority }

            val result = CheckerPipeline.run(chain, ctx(zoomPicked))

            assertEquals(false, result?.shouldBlock)
            assertEquals("push_alert", result?.matchSource)
        }

    @Test
    fun `the withheld-caller decision uses the same setting and picked apps`() {
        // The screening service asks this for a withheld number, which never reaches the checkers.
        assertEquals(zoom, MeetingModeChecker.meetingAppInUse(zoomPicked, activeMeetingApps = setOf(teams, zoom)))
        assertNull(MeetingModeChecker.meetingAppInUse(zoomPicked, activeMeetingApps = setOf(teams)))
        assertNull(MeetingModeChecker.meetingAppInUse(zoomPicked, activeMeetingApps = emptySet()))
        val switchedOff =
            preferencesOf(
                SpamRepository.KEY_MEETING_MODE to false,
                SpamRepository.KEY_MEETING_MODE_APPS to setOf(zoom),
            )
        assertNull(MeetingModeChecker.meetingAppInUse(switchedOff, activeMeetingApps = setOf(zoom)))
    }

    @Test
    fun `meeting mode is the last checker that can stop a call`() {
        IsolatedRepositoryFixture(context).use { fixture ->
            val entries = runBlocking { fixture.repository.traceRules("+12125550123") }.entries

            // Only the allow for a protected series comes after it, so meeting mode silences those too.
            assertEquals(listOf(MeetingModeChecker.MATCH_SOURCE, "regulatory_allow"), entries.takeLast(2).map { it.checkerName })
            assertTrue(entries.dropLast(2).all { it.priority > CheckerPriority.MEETING_MODE })
        }
    }
}
