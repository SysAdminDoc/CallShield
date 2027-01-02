package com.sysadmindoc.callshield.service

import android.app.Application
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.EmergencyCallMemory
import com.sysadmindoc.callshield.service.UncheckedCalls.Entry
import com.sysadmindoc.callshield.service.UncheckedCalls.Reason
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/** Which calls count as having rung without a check, and which never do. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class UncheckedCallsTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val defaultExecutor = CallTimingLog.executor
    private val defaultClock = CallTimingLog.clock
    private var now = 1_765_000_000_000L

    @Before
    fun setUp() {
        UncheckedCalls.resetForTests(context)
        EmergencyCallMemory.clear(context)
        UncheckedCalls.clock = { now }
        UncheckedCalls.isScreening = { true }
        UncheckedCalls.isContact = { _, number -> number == FRIEND }
        CallTimingLog.clock = { now }
        CallTimingLog.executor = Executor { it.run() }
    }

    @After
    fun tearDown() {
        UncheckedCalls.resetForTests(context)
        EmergencyCallMemory.clear(context)
        CallTimingLog.executor = defaultExecutor
        CallTimingLog.clock = defaultClock
        CallTimingLog.resetForTests(context)
    }

    @Test
    fun `a stranger's call Android never asked about counts once`() {
        ring(null)
        ring(STRANGER)
        ring(STRANGER)

        assertEquals(listOf(Entry(Reason.NOT_ASKED, now)), UncheckedCalls.recent(context))
    }

    @Test
    fun `a call CallShield was asked about doesn't count, and doesn't cover another caller`() {
        UncheckedCalls.asked(STRANGER)
        now += 4_000
        ring(STRANGER)
        assertEquals(emptyList<Entry>(), UncheckedCalls.recent(context))

        now += 10_000
        ring("+12125550147")
        assertEquals(1, UncheckedCalls.recent(context).size)
    }

    @Test
    fun `contacts, withheld numbers and calls after an emergency call never count`() {
        ring(FRIEND)
        ring(null)
        ring("")
        UncheckedCalls.note(context, FRIEND, Reason.TIMED_OUT)
        UncheckedCalls.isContact = { _, _ -> null }
        ring(STRANGER)
        UncheckedCalls.isContact = { _, _ -> false }
        EmergencyCallMemory.note(context, now - 59 * 60_000L)
        ring(STRANGER)
        assertEquals(emptyList<Entry>(), UncheckedCalls.recent(context))

        now += 2 * 60_000L
        ring(STRANGER)
        assertEquals(1, UncheckedCalls.recent(context).size)
    }

    @Test
    fun `nothing counts while screening is off, and a count lasts seven days`() {
        UncheckedCalls.isScreening = { false }
        ring(STRANGER)
        assertEquals(emptyList<Entry>(), UncheckedCalls.recent(context))

        UncheckedCalls.isScreening = { true }
        ring(STRANGER)
        now += 7L * 24 * 60 * 60_000 - 1
        assertEquals(1, UncheckedCalls.recent(context).size)
        now += 1
        assertEquals(emptyList<Entry>(), UncheckedCalls.recent(context))
    }

    private fun ring(number: String?) = CallTimingLog.onPhoneState(context, TelephonyManager.EXTRA_STATE_RINGING, number) { null }

    private companion object {
        const val STRANGER = "+12125550184"
        const val FRIEND = "+12125550199"
    }
}
