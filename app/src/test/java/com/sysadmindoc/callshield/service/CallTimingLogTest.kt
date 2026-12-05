package com.sysadmindoc.callshield.service

import android.app.Application
import android.content.Intent
import android.provider.CallLog
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.CallRingTimes
import com.sysadmindoc.callshield.data.CallRingTimes.State.IDLE
import com.sysadmindoc.callshield.data.CallRingTimes.State.OFFHOOK
import com.sysadmindoc.callshield.data.CallRingTimes.State.RINGING
import com.sysadmindoc.callshield.data.CallRingTimes.Transition
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * The PHONE_STATE receiver notes when each call rang, went off hook and ended,
 * so Recent can show how long it rang. Every state arrives twice for an app that
 * reads the call log, once with the number and once without.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class CallTimingLogTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val defaultScope = CallTimeLimitReceiver.scope
    private val defaultExecutor = CallTimingLog.executor
    private val defaultClock = CallTimingLog.clock
    private var now = 1_765_000_000_000L

    @Before
    fun setUp() {
        CallTimingLog.resetForTests(context)
        CallTimingLog.clock = { now }
        CallTimingLog.executor = Executor { it.run() }
        // The same broadcast drives the call time limit; keep it off and on this thread.
        CallTimeLimit.readSettings = { CallTimeLimitPolicy.Settings(enabled = false) }
        CallTimeLimitReceiver.scope = { CoroutineScope(Dispatchers.Unconfined) }
    }

    @After
    fun tearDown() {
        CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_IDLE, null)
        CallTimeLimit.resetForTests()
        CallTimeLimitReceiver.scope = defaultScope
        CallTimingLog.executor = defaultExecutor
        CallTimingLog.clock = defaultClock
        CallTimingLog.resetForTests(context)
    }

    @Test
    fun `an answered call is noted once per state, with its number`() {
        val rang = now
        send(TelephonyManager.EXTRA_STATE_RINGING, null)
        send(TelephonyManager.EXTRA_STATE_RINGING, CALLER)
        now += 4_200
        send(TelephonyManager.EXTRA_STATE_OFFHOOK, CALLER)
        send(TelephonyManager.EXTRA_STATE_OFFHOOK, null)
        now += 60_000
        send(TelephonyManager.EXTRA_STATE_IDLE, null)
        send(TelephonyManager.EXTRA_STATE_IDLE, CALLER)

        val changes = CallTimingLog.read(context)
        assertEquals(
            listOf(
                Transition(RINGING, rang, "5550111"),
                Transition(OFFHOOK, rang + 4_200, "5550111"),
                Transition(IDLE, rang + 64_200, "5550111"),
            ),
            changes,
        )
        // And that's what gives the call's row its ring time.
        val row = CallRingTimes.LoggedCall(CALLER, CallLog.Calls.INCOMING_TYPE, date = rang - 300, durationSeconds = 60)
        assertEquals(listOf(4), CallRingTimes.ringSeconds(listOf(row), changes))
    }

    @Test
    fun `an outgoing call is noted from off hook to idle`() {
        val dialed = now
        send(TelephonyManager.EXTRA_STATE_OFFHOOK, null)
        send(TelephonyManager.EXTRA_STATE_OFFHOOK, FRIEND)
        now += 31_000
        send(TelephonyManager.EXTRA_STATE_IDLE, FRIEND)
        send(TelephonyManager.EXTRA_STATE_IDLE, null)

        assertEquals(
            listOf(Transition(OFFHOOK, dialed, "5550222"), Transition(IDLE, dialed + 31_000, "5550222")),
            CallTimingLog.read(context),
        )
    }

    @Test
    fun `a missed call then the next one keep their own changes`() {
        val first = now
        send(TelephonyManager.EXTRA_STATE_RINGING, CALLER)
        now += 3_000
        send(TelephonyManager.EXTRA_STATE_IDLE, CALLER)
        now += 1_000
        send(TelephonyManager.EXTRA_STATE_RINGING, FRIEND)
        send(TelephonyManager.EXTRA_STATE_RINGING, null)

        assertEquals(
            listOf(
                Transition(RINGING, first, "5550111"),
                Transition(IDLE, first + 3_000, "5550111"),
                Transition(RINGING, first + 4_000, "5550222"),
            ),
            CallTimingLog.read(context),
        )
    }

    @Test
    fun `only the last 30 days and at most 600 changes are kept`() {
        send(TelephonyManager.EXTRA_STATE_RINGING, CALLER)
        now += 31L * 24 * 60 * 60 * 1000
        send(TelephonyManager.EXTRA_STATE_IDLE, null)
        assertEquals(listOf(Transition(IDLE, now, "")), CallTimingLog.read(context))

        val start = now
        repeat(700) { index ->
            now = start + 10_000L * (index + 1)
            send(if (index % 2 == 0) TelephonyManager.EXTRA_STATE_RINGING else TelephonyManager.EXTRA_STATE_IDLE, null)
        }
        val kept = CallTimingLog.read(context)
        assertEquals(600, kept.size)
        assertEquals(start + 10_000L * 101, kept.first().at)
        assertEquals(now, kept.last().at)
    }

    @Test
    fun `a broadcast without a known state notes nothing`() {
        send(null, CALLER)
        send("SOMETHING_ELSE", CALLER)

        assertEquals(emptyList<Transition>(), CallTimingLog.read(context))
    }

    @Suppress("DEPRECATION")
    private fun send(
        state: String?,
        number: String?,
    ) {
        val intent = Intent(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
        if (state != null) intent.putExtra(TelephonyManager.EXTRA_STATE, state)
        if (number != null) intent.putExtra(TelephonyManager.EXTRA_INCOMING_NUMBER, number)
        AnswerHangUpReceiver().onReceive(context, intent)
    }

    private companion object {
        const val CALLER = "+12125550111"
        const val FRIEND = "(212) 555-0222"
    }
}
