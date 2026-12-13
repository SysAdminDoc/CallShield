package com.sysadmindoc.callshield.service

import android.app.Application
import android.content.Context
import android.telecom.Call
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #59: the calls the in-call service sees, and ending only the blocked number's. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LiveCallsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        LiveCalls.connected(true)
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
            if (fails) throw IllegalStateException("Telecom said no")
            rejects++
        }

        override fun disconnect() {
            if (fails) throw IllegalStateException("Telecom said no")
            disconnects++
        }
    }
}
