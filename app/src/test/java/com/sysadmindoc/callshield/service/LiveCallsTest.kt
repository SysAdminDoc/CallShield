package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.telecom.Call
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy
import com.sysadmindoc.callshield.data.LockScreenCallSettings
import com.sysadmindoc.callshield.data.OutgoingCallGuard
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * The calls the in-call service sees: ending only the blocked number's (#59)
 * and hanging up a placed call nobody answers (#53).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LiveCallsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val timers = TestScope(StandardTestDispatcher())
    private var ringTimeout: Int? = 25
    private val offeredAgain = mutableListOf<String>()

    @Before
    fun setUp() {
        LiveCalls.connected(true)
        LiveCalls.scope = timers
        LiveCalls.readRingTimeout = { ringTimeout }
        LiveCalls.offerCallAgain = { _, number -> offeredAgain += number }
    }

    @Test
    fun `a placed call nobody answers is hung up when the ring timeout runs out`() {
        val placed = FakeLine("2125550101", state = Call.STATE_CONNECTING, outgoing = true)
        LiveCalls.added(context, placed)
        placed.state = Call.STATE_DIALING
        LiveCalls.stateChanged(context, placed)

        timers.advanceTimeBy(24_000L)
        assertEquals(0, placed.disconnects)
        timers.advanceTimeBy(1_000L)
        timers.runCurrent()

        assertEquals(1, placed.disconnects)
        assertEquals(context.getString(R.string.outgoing_ring_timeout_hung_up), ShadowToast.getTextOfLatestToast())
        assertEquals(listOf("2125550101"), offeredAgain)
    }

    @Test
    fun `an answered call is never hung up by the ring timeout`() {
        val placed = FakeLine("2125550101", state = Call.STATE_DIALING, outgoing = true)
        LiveCalls.added(context, placed)
        timers.advanceTimeBy(20_000L)

        placed.state = Call.STATE_ACTIVE
        LiveCalls.stateChanged(context, placed)
        timers.advanceTimeBy(60_000L)
        timers.runCurrent()

        assertEquals(0, placed.disconnects)
        assertEquals(emptyList<String>(), offeredAgain)
    }

    @Test
    fun `an emergency call keeps ringing for as long as it takes`() {
        val emergency = FakeLine("911", state = Call.STATE_DIALING, outgoing = true, emergency = true)
        LiveCalls.added(context, emergency)

        timers.advanceTimeBy(120_000L)
        timers.runCurrent()

        assertEquals(0, emergency.disconnects)
        assertEquals(emptyList<String>(), offeredAgain)
    }

    /** #80: an emergency contact may take a while to pick up, or have voicemail. */
    @Test
    fun `a call placed from the lock screen's emergency contacts rings for as long as it takes`() {
        val ann = CallTimeLimitPolicy.TrustedPerson("Ann", "2125550101")
        shadowOf(context as Application).grantPermissions(Manifest.permission.CALL_PHONE)
        LockScreenCall.apply(context, LockScreenCallSettings(enabled = true, people = listOf(ann)))
        try {
            assertTrue(LockScreenCall.call(context, ann.number))
            val help = FakeLine(ann.number, state = Call.STATE_DIALING, outgoing = true)
            val other = FakeLine("2125550199", state = Call.STATE_DIALING, outgoing = true)
            LiveCalls.added(context, help)
            LiveCalls.added(context, other)

            timers.advanceTimeBy(60_000L)
            timers.runCurrent()

            assertEquals(0, help.disconnects)
            assertEquals("any other placed call still ends", 1, other.disconnects)
        } finally {
            LockScreenCall.apply(context, LockScreenCallSettings())
            LockScreenCall.clock = SystemClock::elapsedRealtime
            OutgoingCallGuard.resetForTests()
        }
    }

    @Test
    fun `a call that couldn't be hung up or has no number isn't offered again`() {
        val stuck = FakeLine("2125550101", state = Call.STATE_DIALING, outgoing = true, fails = true)
        val withheld = FakeLine("", state = Call.STATE_DIALING, outgoing = true)
        LiveCalls.added(context, stuck)
        LiveCalls.added(context, withheld)

        timers.advanceTimeBy(30_000L)
        timers.runCurrent()

        assertEquals(1, withheld.disconnects)
        assertEquals(emptyList<String>(), offeredAgain)
    }

    @Test
    fun `Call again opens the dialer with the number and the next placed call takes it down`() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = shadowOf(context.getSystemService(NotificationManager::class.java))
        NotificationHelper.createChannels(context)

        assertTrue(NotificationHelper.showCallAgain(context, "+12125550101", "Ana"))

        val shown = manager.getNotification(NotificationHelper.CALL_AGAIN_NOTIFICATION_ID)
        val action = shown.actions.single()
        assertEquals(context.getString(R.string.outgoing_call_again), action.title.toString())
        assertTrue(
            shown.extras
                .getCharSequence(Notification.EXTRA_TITLE)
                .toString()
                .contains("Ana"),
        )
        for (tap in listOf(shown.contentIntent, action.actionIntent)) {
            val dial = shadowOf(tap).savedIntent
            assertTrue(shadowOf(tap).isActivityIntent)
            assertEquals(Intent.ACTION_DIAL, dial.action)
            assertEquals("tel:+12125550101", Uri.decode(dial.dataString))
        }

        LiveCalls.added(context, FakeLine("2125550101", state = Call.STATE_DIALING, outgoing = true))
        assertNull(manager.getNotification(NotificationHelper.CALL_AGAIN_NOTIFICATION_ID))
    }

    /** 911 is never timed, and it used to leave the last call's "Call again" sitting there. */
    @Test
    fun `an emergency call takes Call again down too`() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = shadowOf(context.getSystemService(NotificationManager::class.java))
        NotificationHelper.createChannels(context)
        assertTrue(NotificationHelper.showCallAgain(context, "+12125550101", "Ana"))

        LiveCalls.added(context, FakeLine("911", state = Call.STATE_DIALING, outgoing = true, emergency = true))

        assertNull(manager.getNotification(NotificationHelper.CALL_AGAIN_NOTIFICATION_ID))
    }

    /** The in-call service can bind after the other end picked up, and no ring timer starts then. */
    @Test
    fun `a placed call that's already answered takes Call again down too`() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = shadowOf(context.getSystemService(NotificationManager::class.java))
        NotificationHelper.createChannels(context)
        assertTrue(NotificationHelper.showCallAgain(context, "+12125550101", "Ana"))

        LiveCalls.added(context, FakeLine("+12125550199", state = Call.STATE_ACTIVE))
        assertNotNull("an incoming call leaves it", manager.getNotification(NotificationHelper.CALL_AGAIN_NOTIFICATION_ID))

        LiveCalls.added(context, FakeLine("+12125550101", state = Call.STATE_ACTIVE, outgoing = true))
        assertNull(manager.getNotification(NotificationHelper.CALL_AGAIN_NOTIFICATION_ID))
    }

    @Test
    fun `a call that rings out isn't offered again while a newer one is going`() {
        val first = FakeLine("2125550101", state = Call.STATE_DIALING, outgoing = true)
        LiveCalls.added(context, first)
        timers.advanceTimeBy(20_000L)
        val second = FakeLine("2125550102", state = Call.STATE_ACTIVE, outgoing = true)
        LiveCalls.added(context, second)

        timers.advanceTimeBy(6_000L)
        timers.runCurrent()

        assertEquals(1, first.disconnects)
        assertEquals(emptyList<String>(), offeredAgain)
    }

    @Test
    fun `a newer call that already ended doesn't hold the offer back`() {
        val first = FakeLine("2125550101", state = Call.STATE_DIALING, outgoing = true)
        LiveCalls.added(context, first)
        val second = FakeLine("2125550102", state = Call.STATE_ACTIVE, outgoing = true)
        LiveCalls.added(context, second)
        second.state = Call.STATE_DISCONNECTED
        LiveCalls.stateChanged(context, second)

        timers.advanceTimeBy(26_000L)
        timers.runCurrent()

        assertEquals(listOf("2125550101"), offeredAgain)
    }

    /** Reading the name takes a moment, and a call placed in it had nothing to take down yet. */
    @Test
    fun `a call placed while Call again is being put up takes it down`() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = shadowOf(context.getSystemService(NotificationManager::class.java))
        NotificationHelper.createChannels(context)
        LiveCalls.offerCallAgain = { app, number ->
            LiveCalls.added(app, FakeLine("2125550102", state = Call.STATE_DIALING, outgoing = true))
            NotificationHelper.showCallAgain(app, number, null)
        }
        LiveCalls.added(context, FakeLine("2125550101", state = Call.STATE_DIALING, outgoing = true))

        timers.advanceTimeBy(26_000L)
        timers.runCurrent()

        assertNull(manager.getNotification(NotificationHelper.CALL_AGAIN_NOTIFICATION_ID))
    }

    @Test
    fun `whether a caller is still up is known unless a hidden number could be theirs`() {
        val waiting = FakeLine("(212) 555-0101", state = Call.STATE_RINGING)
        LiveCalls.added(context, waiting)
        LiveCalls.added(context, FakeLine("2125550199", state = Call.STATE_ACTIVE, outgoing = true))
        assertEquals(true, LiveCalls.incomingUp("+12125550101"))
        assertEquals("a placed call isn't the caller's", false, LiveCalls.incomingUp("+12125550199"))

        waiting.state = Call.STATE_DISCONNECTED
        assertEquals(false, LiveCalls.incomingUp("+12125550101"))

        LiveCalls.added(context, FakeLine("", state = Call.STATE_ACTIVE))
        assertNull("the hidden one could be them", LiveCalls.incomingUp("+12125550177"))
        assertEquals("seen ending", false, LiveCalls.incomingUp("+12125550101"))
        LiveCalls.removed(waiting)
        assertEquals("seen ending and gone", false, LiveCalls.incomingUp("+12125550101"))
        LiveCalls.connected(false)
        assertNull(LiveCalls.incomingUp("+12125550101"))
    }

    @Test
    fun `with the ring timeout off a placed call rings on`() {
        ringTimeout = null
        val placed = FakeLine("2125550101", state = Call.STATE_DIALING, outgoing = true)
        LiveCalls.added(context, placed)

        timers.advanceTimeBy(120_000L)
        timers.runCurrent()

        assertEquals(0, placed.disconnects)
    }

    @Test
    fun `a placed call the other side turned down isn't hung up again`() {
        val placed = FakeLine("2125550101", state = Call.STATE_DIALING, outgoing = true)
        LiveCalls.added(context, placed)
        timers.advanceTimeBy(5_000L)

        placed.state = Call.STATE_DISCONNECTED
        LiveCalls.stateChanged(context, placed)
        LiveCalls.removed(placed)
        timers.advanceTimeBy(60_000L)
        timers.runCurrent()

        assertEquals(0, placed.disconnects)
        assertEquals(emptyList<String>(), offeredAgain)
    }

    @Test
    fun `an incoming call is never timed`() {
        val ringing = FakeLine("2125550101", state = Call.STATE_RINGING)
        LiveCalls.added(context, ringing)

        timers.advanceTimeBy(120_000L)
        timers.runCurrent()

        assertEquals(0, ringing.rejects + ringing.disconnects)
    }

    @After
    fun tearDown() {
        LiveCalls.resetForTests()
    }

    @Test
    fun `without the in-call service the calls can't be told apart`() {
        LiveCalls.connected(false)

        assertNull(LiveCalls.endCallsFrom("+12125550101"))
    }

    @Test
    fun `a ringing call from the blocked number is rejected and no other call is touched`() {
        val blocked = FakeLine("(212) 555-0101", state = Call.STATE_RINGING)
        val other = FakeLine("+12125550102", state = Call.STATE_ACTIVE)
        LiveCalls.added(context, blocked)
        LiveCalls.added(context, other)

        assertEquals(1, LiveCalls.endCallsFrom("+12125550101"))

        assertEquals(1, blocked.rejects)
        assertEquals(0, blocked.disconnects)
        assertEquals(0, other.rejects + other.disconnects)
    }

    @Test
    fun `an answered call from the blocked number is hung up`() {
        val blocked = FakeLine("2125550101", state = Call.STATE_ACTIVE)
        val waiting = FakeLine("2125550103", state = Call.STATE_RINGING)
        LiveCalls.added(context, blocked)
        LiveCalls.added(context, waiting)

        assertEquals(1, LiveCalls.endCallsFrom("+12125550101"))

        assertEquals(1, blocked.disconnects)
        assertEquals(0, blocked.rejects)
        assertEquals(0, waiting.rejects + waiting.disconnects)
    }

    @Test
    fun `a call the user placed to the number is left up`() {
        val placed = FakeLine("2125550101", state = Call.STATE_ACTIVE, outgoing = true)
        LiveCalls.added(context, placed)

        assertEquals(0, LiveCalls.endCallsFrom("2125550101"))
        assertEquals(0, placed.rejects + placed.disconnects)
    }

    @Test
    fun `an emergency call is never hung up`() {
        val emergency = FakeLine("911", state = Call.STATE_ACTIVE, emergency = true)
        LiveCalls.added(context, emergency)

        assertEquals(0, LiveCalls.endCallsFrom("911"))
        assertEquals(0, emergency.rejects + emergency.disconnects)
    }

    @Test
    fun `calls already ending or gone are left alone`() {
        val ending = FakeLine("2125550101", state = Call.STATE_DISCONNECTING)
        val gone = FakeLine("2125550101", state = Call.STATE_RINGING)
        LiveCalls.added(context, ending)
        LiveCalls.added(context, gone)
        LiveCalls.removed(gone)

        assertEquals(0, LiveCalls.endCallsFrom("2125550101"))
        assertEquals(0, ending.rejects + ending.disconnects + gone.rejects + gone.disconnects)
    }

    @Test
    fun `a call that won't end isn't counted and the next one still is`() {
        val stuck = FakeLine("2125550101", state = Call.STATE_RINGING, fails = true)
        val held = FakeLine("2125550101", state = Call.STATE_HOLDING)
        LiveCalls.added(context, stuck)
        LiveCalls.added(context, held)

        assertEquals(1, LiveCalls.endCallsFrom("2125550101"))
        assertEquals(1, held.disconnects)
    }

    @Test
    fun `the service going away forgets its calls`() {
        val line = FakeLine("2125550101", state = Call.STATE_RINGING)
        LiveCalls.added(context, line)
        LiveCalls.connected(false)
        LiveCalls.connected(true)

        assertEquals(0, LiveCalls.endCallsFrom("2125550101"))
        assertEquals(0, line.rejects)
    }

    private class FakeLine(
        override val number: String,
        override var state: Int,
        override val outgoing: Boolean = false,
        override val emergency: Boolean = false,
        private val fails: Boolean = false,
    ) : LiveCalls.Line {
        var rejects = 0
        var disconnects = 0

        override fun reject() {
            if (fails) error("Telecom said no")
            rejects++
        }

        override fun disconnect() {
            if (fails) error("Telecom said no")
            disconnects++
        }
    }
}
