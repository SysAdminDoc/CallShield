package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.telecom.Call
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy
import com.sysadmindoc.callshield.data.EmergencyCallMemory
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.LockScreenCallSettings
import com.sysadmindoc.callshield.data.OutgoingCallGuard
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.ui.CallInsteadActivity
import com.sysadmindoc.callshield.ui.PostCallActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowToast
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class CallTimeLimitTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val alarms = FakeAlarms()
    private val calls = FakeCalls()
    private val knownNumbers = mutableSetOf<String>()
    private val defaultScope = CallTimeLimitReceiver.scope
    private var now = 1_000_000L
    private var wall = 1_700_000_000_000L
    private var settings = CallTimeLimitPolicy.Settings(enabled = true)
    private var reminder = ""

    @Before
    fun setUp() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        NotificationHelper.createChannels(context)
        notificationManager.cancelAll()
        CallTimeLimit.clock = { now }
        CallTimeLimit.wallClock = { wall }
        CallTimeLimit.alarms = alarms
        CallTimeLimit.callControl = calls
        CallTimeLimit.readSettings = { settings }
        CallTimeLimit.isKnownCaller = { _, number -> number in knownNumbers }
        CallTimeLimit.readReminder = { _, _ -> reminder }
        // The trusted list and the emergency window are read from the store, in the tests about them.
        CallTimeLimit.isHelp = { context, number -> LockScreenCall.placed(context, number) }
        CallTimeLimitReceiver.scope = { CoroutineScope(Dispatchers.Unconfined) }
        // The ring timeout's own tests are in LiveCallsTest; here it stays off without reading the store.
        LiveCalls.readRingTimeout = { null }
    }

    @After
    fun tearDown() {
        CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_IDLE, null)
        shadowOf(Looper.getMainLooper()).idle()
        ShadowSettings.setCanDrawOverlays(false)
        CallTimeLimit.resetForTests()
        LiveCalls.resetForTests()
        CallInsteadActivity.takeDialerJustOpened()
        CallTimeLimitReceiver.scope = defaultScope
        notificationManager.cancelAll()
    }

    @Test
    fun `an answered call arms the warning 30 seconds before the limit and the hang-up at it`() {
        val start = now
        answer(STRANGER)

        assertEquals(start + 10 * MINUTE - 30_000L, alarms.at[CallTimeLimit.ACTION_WARN])
        assertEquals(start + 10 * MINUTE, alarms.at[CallTimeLimit.ACTION_END])
    }

    /** #80: a call to an emergency contact from the lock screen isn't cut off. */
    @Test
    fun `a call placed from the lock screen's emergency contacts has no limit`() {
        CallTimeLimit.isHelp = { _, number -> number == STRANGER }

        answer(STRANGER)

        assertNull(alarms.at[CallTimeLimit.ACTION_WARN])
        assertNull(alarms.at[CallTimeLimit.ACTION_END])
        assertTrue(CallTimeLimit.current(context)!!.exempt)
        CallTimeLimit.onOutgoingAnswered(context)
        assertNull("the answer doesn't start one either", alarms.at[CallTimeLimit.ACTION_END])
    }

    /** #80: Android sends no broadcast for a second call, so the limit of the first one would end it. */
    @Test
    fun `an emergency contact called beside a limited call stops the limit for good`() {
        val person = CallTimeLimitPolicy.TrustedPerson("Ann", "+15551234567")
        LockScreenCall.clock = { now }
        LockScreenCall.apply(context, LockScreenCallSettings(enabled = true, people = listOf(person)))
        try {
            calls.state = TelephonyManager.CALL_STATE_OFFHOOK
            answer(STRANGER)
            assertFalse("no Phone permission, so Android doesn't take the call", LockScreenCall.call(context, person.number))
            assertNotNull("a call that wasn't placed leaves the limit running", alarms.at[CallTimeLimit.ACTION_END])

            shadowOf(context).grantPermissions(Manifest.permission.CALL_PHONE)
            assertTrue(LockScreenCall.call(context, person.number))
            now += 11 * MINUTE
            runBlocking {
                CallTimeLimit.warn(context)
                CallTimeLimit.end(context)
            }

            assertEquals("nothing is hung up", 0, calls.endCalls)
            assertNull(alarms.at[CallTimeLimit.ACTION_END])
            assertNull(warning())
        } finally {
            LockScreenCall.apply(context, LockScreenCallSettings())
            LockScreenCallService.resetForTest()
            LockScreenCall.clock = SystemClock::elapsedRealtime
            OutgoingCallGuard.resetForTests()
        }
    }

    /** The same call placed from the ordinary phone app, which only the in-call service sees. */
    @Test
    fun `911 or an emergency contact called beside a limited call stops the limit`() {
        for (help in listOf("911", FRIEND)) {
            CallTimeLimit.isHelp = { _, number -> number == FRIEND }
            answer(STRANGER)
            LiveCalls.added(context, Line(Call.STATE_DIALING, outgoing = true, number = "+12129460197"))
            assertNotNull("any other second call leaves it running", alarms.at[CallTimeLimit.ACTION_END])

            LiveCalls.added(context, Line(Call.STATE_DIALING, outgoing = true, number = help))

            assertNull(help, alarms.at[CallTimeLimit.ACTION_END])
            assertTrue(CallTimeLimit.current(context)!!.exempt)
            hangUpByUser()
        }
    }

    @Test
    fun `All calls still leaves emergency numbers, emergency contacts and the operator's call back alone`() {
        val fixture = IsolatedRepositoryFixture(context)
        SpamRepository.replaceInstanceForTests(fixture.repository)
        CallTimeLimit.resetForTests()
        val isHelp = CallTimeLimit.isHelp
        try {
            assertTrue(await { fixture.repository.addToWhitelist(FRIEND, isEmergency = true) })
            assertTrue(await { fixture.repository.addToWhitelist("+12129460196") })
            EmergencyCallMemory.clear(context)

            assertTrue(await { isHelp(context, "911") })
            assertTrue(await { isHelp(context, FRIEND) })
            assertFalse("trusted, but not for emergencies", await { isHelp(context, "+12129460196") })
            assertFalse(await { isHelp(context, STRANGER) })

            EmergencyCallMemory.note(context, System.currentTimeMillis() - MINUTE)
            assertTrue(await { isHelp(context, STRANGER) })
        } finally {
            EmergencyCallMemory.clear(context)
            SpamRepository.replaceInstanceForTests(null)
            fixture.close()
        }
    }

    /** #80: the limit runs out in the same moment the emergency contact is called. */
    @Test
    fun `an emergency contact called while the limit is hanging up isn't cut off`() {
        val person = CallTimeLimitPolicy.TrustedPerson("Ann", "+15551234567")
        LockScreenCall.clock = { now }
        LockScreenCall.apply(context, LockScreenCallSettings(enabled = true, people = listOf(person)))
        try {
            shadowOf(context).grantPermissions(Manifest.permission.CALL_PHONE)
            answer(STRANGER)
            now += 11 * MINUTE
            // end() has read the session and asks for the call state when the button is pressed.
            calls.onCallState = { LockScreenCall.call(context, person.number) }

            runBlocking { CallTimeLimit.end(context) }

            assertEquals("nothing is hung up", 0, calls.endCalls)
            assertTrue(CallTimeLimit.current(context)!!.exempt)
        } finally {
            calls.onCallState = {}
            LockScreenCall.apply(context, LockScreenCallSettings())
            LockScreenCallService.resetForTest()
            LockScreenCall.clock = SystemClock::elapsedRealtime
            OutgoingCallGuard.resetForTests()
        }
    }

    /** #59, #53: the time a call rings before it's answered doesn't count. */
    @Test
    fun `an incoming call that rang 40 seconds gets the whole limit from the answer`() {
        assertFalse(CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_RINGING, STRANGER))
        now += 40_000L
        val answeredAt = now
        answer(STRANGER)

        assertEquals(answeredAt, CallTimeLimit.current(context)!!.startedAt)
        assertEquals(answeredAt + 10 * MINUTE - 30_000L, alarms.at[CallTimeLimit.ACTION_WARN])
        assertEquals(answeredAt + 10 * MINUTE, alarms.at[CallTimeLimit.ACTION_END])
    }

    /** #53, #59: with the in-call service bound, a placed call's ringing doesn't count either. */
    @Test
    fun `a placed call that rang 25 seconds gets the whole limit from its answer`() {
        LiveCalls.connected(true)
        val placed = Line(Call.STATE_DIALING, outgoing = true)
        val dialedAt = now
        answer(null)
        LiveCalls.added(context, placed)
        assertEquals("off hook comes at dialing", dialedAt + 10 * MINUTE, alarms.at[CallTimeLimit.ACTION_END])

        now += 25_000L
        val answeredAt = now
        placed.state = Call.STATE_ACTIVE
        LiveCalls.stateChanged(context, placed)

        assertEquals(answeredAt, CallTimeLimit.current(context)!!.startedAt)
        assertEquals(answeredAt + 10 * MINUTE - 30_000L, alarms.at[CallTimeLimit.ACTION_WARN])
        assertEquals(answeredAt + 10 * MINUTE, alarms.at[CallTimeLimit.ACTION_END])

        // Back from hold, or the same state twice: the answer only moves it once.
        now += MINUTE
        placed.state = Call.STATE_HOLDING
        LiveCalls.stateChanged(context, placed)
        placed.state = Call.STATE_ACTIVE
        LiveCalls.stateChanged(context, placed)
        assertEquals(answeredAt + 10 * MINUTE, alarms.at[CallTimeLimit.ACTION_END])
    }

    @Test
    fun `a placed call answered before the limit is armed counts from the answer`() {
        LiveCalls.connected(true)
        val placed = Line(Call.STATE_DIALING, outgoing = true)
        assertTrue(CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_OFFHOOK, null))
        LiveCalls.added(context, placed)
        now += 20_000L
        placed.state = Call.STATE_ACTIVE
        LiveCalls.stateChanged(context, placed)

        runBlocking { CallTimeLimit.arm(context) }

        assertEquals(now + 10 * MINUTE, alarms.at[CallTimeLimit.ACTION_END])
    }

    @Test
    fun `a warning that came while the placed call rang comes back before the new end`() {
        settings = settings.copy(minutes = 5)
        LiveCalls.connected(true)
        val placed = Line(Call.STATE_DIALING, outgoing = true)
        answer(null)
        LiveCalls.added(context, placed)
        reachWarning()
        assertNotNull(warning())

        now += 10_000L
        placed.state = Call.STATE_ACTIVE
        LiveCalls.stateChanged(context, placed)

        assertNull("the early warning is withdrawn", warning())
        assertFalse(CallTimeLimit.current(context)!!.warned)
        assertEquals(now + 5 * MINUTE - 30_000L, alarms.at[CallTimeLimit.ACTION_WARN])
    }

    @Test
    fun `an answer beside another call leaves the limit where it is`() {
        LiveCalls.connected(true)
        val first = Line(Call.STATE_ACTIVE, outgoing = false)
        val start = now
        answer(STRANGER)
        LiveCalls.added(context, first)
        first.state = Call.STATE_HOLDING
        val placed = Line(Call.STATE_DIALING, outgoing = true)
        LiveCalls.added(context, placed)

        now += 30_000L
        placed.state = Call.STATE_ACTIVE
        LiveCalls.stateChanged(context, placed)

        assertEquals(start, CallTimeLimit.current(context)!!.startedAt)
        assertEquals(start + 10 * MINUTE, alarms.at[CallTimeLimit.ACTION_END])
    }

    @Test
    fun `a placed call already up when the service binds keeps its start`() {
        LiveCalls.connected(true)
        val start = now
        answer(null)
        now += MINUTE

        LiveCalls.added(context, Line(Call.STATE_ACTIVE, outgoing = true))

        assertEquals(start, CallTimeLimit.current(context)!!.startedAt)
        assertEquals(start + 10 * MINUTE, alarms.at[CallTimeLimit.ACTION_END])
    }

    @Test
    fun `nothing is armed while the limit is off`() {
        settings = settings.copy(enabled = false)
        answer(STRANGER)

        assertTrue(alarms.at.isEmpty())
        assertEquals(0L, CallTimeLimit.current(context)!!.deadline)
    }

    @Test
    fun `each broadcast's second copy changes nothing, and the number fills in from either`() {
        val start = now
        assertFalse(CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_RINGING, STRANGER))
        assertFalse(CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_RINGING, null))
        assertTrue(CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_OFFHOOK, null))
        assertEquals("the ringing number carries over", STRANGER, CallTimeLimit.current(context)!!.number)
        runBlocking { CallTimeLimit.arm(context) }

        now += MINUTE
        assertFalse(CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_OFFHOOK, STRANGER))
        runBlocking { CallTimeLimit.arm(context) }
        assertEquals(start + 10 * MINUTE, alarms.at[CallTimeLimit.ACTION_END])

        // A call placed from this phone has no ringing; its number comes with the second copy.
        hangUpByUser()
        assertTrue(CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_OFFHOOK, null))
        assertEquals("", CallTimeLimit.current(context)!!.number)
        assertFalse(CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_OFFHOOK, FRIEND))
        assertEquals(FRIEND, CallTimeLimit.current(context)!!.number)
    }

    @Test
    fun `hanging up first clears the alarms and the warning`() {
        answer(STRANGER)
        reachWarning()
        assertNotNull(warning())

        hangUpByUser()

        assertTrue(alarms.at.isEmpty())
        assertNull(warning())
        assertNull(CallTimeLimit.current(context))
    }

    @Test
    fun `the warning counts down to the limit and offers Extend and a call to the trusted person`() {
        settings = settings.copy(trustedPerson = ANN)
        answer(STRANGER)
        reachWarning()

        val notification = warning()!!
        assertEquals(NotificationHelper.CHANNEL_CALL_TIME_LIMIT, notification.channelId)
        assertEquals(
            NotificationManager.IMPORTANCE_HIGH,
            notificationManager.getNotificationChannel(NotificationHelper.CHANNEL_CALL_TIME_LIMIT).importance,
        )
        assertEquals(context.getString(R.string.call_time_limit_warning_title), notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(wall + 30_000L, notification.`when`)
        assertTrue(notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertTrue(notification.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertEquals(
            listOf(context.getString(R.string.call_time_limit_extend), context.getString(R.string.call_time_limit_call_instead, "Ann")),
            notification.actions.map { it.title.toString() },
        )
    }

    /** #60: with "Display over other apps" the warning is also a card over the call screen. */
    @Test
    fun `with overlay access the warning is also a large card with the countdown and both choices`() {
        ShadowSettings.setCanDrawOverlays(true)
        settings = settings.copy(trustedPerson = ANN)
        answer(STRANGER)
        reachWarning()
        shadowOf(Looper.getMainLooper()).idle()

        assertNotNull("the notification still warns", warning())
        val card = CallTimeLimitCard.shownForTests!!
        assertEquals(
            listOf(
                context.resources.getQuantityString(R.plurals.call_time_limit_card_countdown, 30, 30),
                context.getString(R.string.call_time_limit_warning_text),
                context.getString(R.string.call_time_limit_extend),
                context.getString(R.string.call_time_limit_call_instead, "Ann"),
                context.getString(R.string.overlay_action_dismiss),
            ),
            texts(card),
        )
    }

    @Test
    fun `the card shows over the call screen of a locked phone`() {
        ShadowSettings.setCanDrawOverlays(true)
        answer(STRANGER)
        reachWarning()
        shadowOf(Looper.getMainLooper()).idle()

        val params = CallTimeLimitCard.shownForTests!!.layoutParams as WindowManager.LayoutParams
        assertTrue(params.flags and SHOW_OVER_LOCKED_CALL != 0)
        assertEquals("nothing private on it", 0, params.flags and WindowManager.LayoutParams.FLAG_SECURE)
    }

    /** Nothing would take that card down again: the end of the call already ran. */
    @Test
    fun `a call that ends while the question is read gets no card`() {
        ShadowSettings.setCanDrawOverlays(true)
        CallTimeLimit.readReminder = { _, _ ->
            CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_IDLE, null)
            "What's the dog's name?"
        }
        answer(STRANGER)

        reachWarning()
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(CallTimeLimitCard.shownForTests)
    }

    /** #53: during the call the card is what's on screen, so it carries the question to ask. */
    @Test
    fun `the card shows the question the user set for this caller, and none when there is none`() {
        ShadowSettings.setCanDrawOverlays(true)
        reminder = "What's the dog's name?"
        answer(STRANGER)
        reachWarning()
        shadowOf(Looper.getMainLooper()).idle()

        val line = context.getString(R.string.overlay_trusted_reminder, "What's the dog's name?")
        assertEquals(context.getString(R.string.call_time_limit_warning_text), texts(CallTimeLimitCard.shownForTests!!)[1])
        assertEquals(line, texts(CallTimeLimitCard.shownForTests!!)[2])
        // A caller watching a shared screen must not read the question before it's asked.
        val params = CallTimeLimitCard.shownForTests!!.layoutParams as WindowManager.LayoutParams
        assertTrue(params.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
    }

    @Test
    fun `a failed reminder lookup still shows the warning card`() {
        ShadowSettings.setCanDrawOverlays(true)
        CallTimeLimit.readReminder = { _, _ -> error("database gone") }
        answer(STRANGER)
        reachWarning()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(context.getString(R.string.call_time_limit_warning_text) in texts(CallTimeLimitCard.shownForTests!!))
    }

    @Test
    fun `Extend on the card adds five minutes and takes the card down`() {
        ShadowSettings.setCanDrawOverlays(true)
        answer(STRANGER)
        reachWarning()
        shadowOf(Looper.getMainLooper()).idle()
        val deadline = CallTimeLimit.current(context)!!.deadline

        button(context.getString(R.string.call_time_limit_extend)).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(deadline + 5 * MINUTE, CallTimeLimit.current(context)!!.deadline)
        assertNull(CallTimeLimitCard.shownForTests)
        assertNull(warning())
        assertEquals(context.getString(R.string.call_time_limit_extended), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `Call instead on the card opens the same screen as the notification`() {
        ShadowSettings.setCanDrawOverlays(true)
        settings = settings.copy(trustedPerson = ANN)
        answer(STRANGER)
        reachWarning()
        shadowOf(Looper.getMainLooper()).idle()

        button(context.getString(R.string.call_time_limit_call_instead, "Ann")).performClick()

        val started = shadowOf(context).nextStartedActivity
        assertEquals(CallInsteadActivity::class.java.name, started.component?.className)
        assertEquals(ANN.number, started.getStringExtra(CallInsteadActivity.EXTRA_NUMBER))
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertNull(CallTimeLimitCard.shownForTests)
    }

    @Test
    fun `with no extending for unknown callers the card offers no Extend either`() {
        ShadowSettings.setCanDrawOverlays(true)
        settings = settings.copy(trustedPerson = ANN, strictUnknown = true)
        answer(STRANGER)
        reachWarning()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(context.getString(R.string.call_time_limit_extend) in texts(CallTimeLimitCard.shownForTests!!))
    }

    @Test
    fun `the card goes when the call ends, when it's dismissed, or once the time is up`() {
        ShadowSettings.setCanDrawOverlays(true)
        answer(STRANGER)
        reachWarning()
        shadowOf(Looper.getMainLooper()).idle()
        hangUpByUser()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull("call ended", CallTimeLimitCard.shownForTests)

        answer(STRANGER)
        reachWarning()
        shadowOf(Looper.getMainLooper()).idle()
        button(context.getString(R.string.overlay_action_dismiss)).performClick()
        assertNull("dismissed", CallTimeLimitCard.shownForTests)
        assertNotNull("the notification stays", warning())

        hangUpByUser()
        answer(STRANGER)
        reachWarning()
        shadowOf(Looper.getMainLooper()).idle()
        now = CallTimeLimit.current(context)!!.deadline + 5_000L
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertNull("time's up", CallTimeLimitCard.shownForTests)
    }

    @Test
    fun `without overlay access only the notification warns`() {
        ShadowSettings.setCanDrawOverlays(false)
        answer(STRANGER)
        reachWarning()
        shadowOf(Looper.getMainLooper()).idle()

        assertNotNull(warning())
        assertNull(CallTimeLimitCard.shownForTests)
    }

    @Test
    fun `a contact talks past the limit when it only covers numbers not in contacts`() {
        knownNumbers += FRIEND
        answer(FRIEND)
        reachWarning()

        assertNull(warning())
        assertTrue(alarms.at.isEmpty())
        assertTrue(CallTimeLimit.current(context)!!.exempt)
        now += 30_000L
        runBlocking { CallTimeLimit.end(context) }
        assertEquals(0, calls.endCalls)
    }

    @Test
    fun `the trusted person counts as known, and isn't offered a call to themselves`() {
        settings = settings.copy(trustedPerson = ANN)
        answer("+1" + ANN.number)
        reachWarning()
        assertNull(warning())

        hangUpByUser()
        settings = settings.copy(scope = CallTimeLimitPolicy.Scope.ALL_CALLS)
        answer("+1" + ANN.number)
        reachWarning()
        assertEquals(listOf(context.getString(R.string.call_time_limit_extend)), warning()!!.actions.map { it.title.toString() })
    }

    @Test
    fun `a hidden number gets the limit`() {
        knownNumbers += ""
        answer(null)
        reachWarning()

        assertNotNull(warning())
    }

    @Test
    fun `All calls limits contacts too`() {
        settings = settings.copy(scope = CallTimeLimitPolicy.Scope.ALL_CALLS)
        knownNumbers += FRIEND
        answer(FRIEND)
        reachWarning()
        assertNotNull(warning())

        reachLimit()
        assertEquals(1, calls.endCalls)
    }

    @Test
    fun `Extend moves the limit five minutes and only works once per warning`() {
        val start = now
        answer(STRANGER)
        reachWarning()

        CallTimeLimitReceiver().onReceive(context, Intent(context, CallTimeLimitReceiver::class.java).setAction(CallTimeLimit.ACTION_EXTEND))

        assertEquals(context.getString(R.string.call_time_limit_extended), ShadowToast.getTextOfLatestToast())
        assertEquals(start + 15 * MINUTE, alarms.at[CallTimeLimit.ACTION_END])
        assertEquals(start + 15 * MINUTE - 30_000L, alarms.at[CallTimeLimit.ACTION_WARN])
        assertNull(warning())
        assertFalse("no second extension before the next warning", CallTimeLimit.extend(context))

        // The old hang-up alarm, if it still fires, doesn't end the call early.
        now = start + 10 * MINUTE
        runBlocking { CallTimeLimit.end(context) }
        assertEquals(0, calls.endCalls)
        assertEquals(start + 15 * MINUTE, alarms.at[CallTimeLimit.ACTION_END])
    }

    @Test
    fun `with no extending for unknown callers a stranger's warning only offers the trusted person`() {
        settings = settings.copy(trustedPerson = ANN, strictUnknown = true)
        answer(STRANGER)
        reachWarning()

        assertEquals(listOf(context.getString(R.string.call_time_limit_call_instead, "Ann")), warning()!!.actions.map { it.title.toString() })
        assertFalse("an Extend sent anyway adds no time", CallTimeLimit.extend(context))
        reachLimit()
        assertEquals(1, calls.endCalls)
    }

    @Test
    fun `no extending for unknown callers still lets a contact have more time under All calls`() {
        settings = settings.copy(scope = CallTimeLimitPolicy.Scope.ALL_CALLS, strictUnknown = true)
        knownNumbers += FRIEND
        answer(FRIEND)
        reachWarning()

        assertEquals(listOf(context.getString(R.string.call_time_limit_extend)), warning()!!.actions.map { it.title.toString() })
        assertTrue(CallTimeLimit.extend(context))
    }

    @Test
    fun `at the limit the call is hung up and a quiet notice says why`() {
        answer(STRANGER)
        reachWarning()
        reachLimit()

        assertEquals(1, calls.endCalls)
        assertTrue(alarms.at.isEmpty())
        assertNull(warning())
        val ended = notification(NotificationHelper.CALL_TIME_LIMIT_ENDED_ID)!!
        assertEquals(context.getString(R.string.call_time_limit_ended_text), ended.extras.getString(Notification.EXTRA_TEXT))

        // The broadcasts for the hang-up don't take the notice away.
        hangUpByUser()
        assertNotNull(notification(NotificationHelper.CALL_TIME_LIMIT_ENDED_ID))
    }

    @Test
    fun `a call that can't be ended says so`() {
        calls.endResult = false
        answer(STRANGER)
        reachWarning()
        reachLimit()

        val ended = notification(NotificationHelper.CALL_TIME_LIMIT_ENDED_ID)!!
        assertEquals(context.getString(R.string.call_time_limit_not_ended_text), ended.extras.getString(Notification.EXTRA_TEXT))
    }

    @Test
    fun `a second call ringing at the limit isn't the one rejected`() {
        answer(STRANGER)
        reachWarning()
        calls.state = TelephonyManager.CALL_STATE_RINGING
        reachLimit()

        assertEquals(0, calls.endCalls)
        assertEquals(now + CallTimeLimit.RINGING_RETRY_MS, alarms.at[CallTimeLimit.ACTION_END])

        calls.state = TelephonyManager.CALL_STATE_OFFHOOK
        now += CallTimeLimit.RINGING_RETRY_MS
        runBlocking { CallTimeLimit.end(context) }
        assertEquals(1, calls.endCalls)
    }

    @Test
    fun `a late alarm with no warning shown still checks who's on the line`() {
        knownNumbers += FRIEND
        answer(FRIEND)
        reachLimit()

        assertEquals(0, calls.endCalls)
        assertTrue(CallTimeLimit.current(context)!!.exempt)
    }

    @Test
    fun `a call that ended while the process was gone is cleared at the warning`() {
        answer(STRANGER)
        calls.state = TelephonyManager.CALL_STATE_IDLE
        reachWarning()

        assertNull(warning())
        assertNull(CallTimeLimit.current(context))
    }

    @Test
    fun `the limit carries on from the alarms after the process is gone`() {
        settings = settings.copy(trustedPerson = ANN)
        answer(STRANGER)
        now += 10 * MINUTE - 30_000L

        // A fresh receiver, as Android starts one in a new process; only the saved call remains.
        CallTimeLimitReceiver().onReceive(context, Intent(context, CallTimeLimitReceiver::class.java).setAction(CallTimeLimit.ACTION_WARN))
        assertNotNull(warning())
        now += 30_000L
        CallTimeLimitReceiver().onReceive(context, Intent(context, CallTimeLimitReceiver::class.java).setAction(CallTimeLimit.ACTION_END))
        assertEquals(1, calls.endCalls)
    }

    @Test
    fun `a call saved before a reboot is forgotten`() {
        answer(STRANGER)
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 7)

        assertNull(CallTimeLimit.current(context))
        assertTrue("the next call starts fresh", CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_OFFHOOK, FRIEND))
        assertEquals(FRIEND, CallTimeLimit.current(context)!!.number)
    }

    @Test
    fun `the phone state receiver starts the limit`() {
        val intent =
            Intent(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
                .putExtra(TelephonyManager.EXTRA_STATE, TelephonyManager.EXTRA_STATE_OFFHOOK)
                .putExtra(TelephonyManager.EXTRA_INCOMING_NUMBER, STRANGER)

        AnswerHangUpReceiver().onReceive(context, intent)

        assertEquals(STRANGER, CallTimeLimit.current(context)!!.number)
        assertEquals(now + 10 * MINUTE, alarms.at[CallTimeLimit.ACTION_END])
    }

    @Test
    fun `the phone state receiver notes a call to 911, and not one that rang here`() {
        fun state(
            state: String,
            number: String,
        ) = EmergencyCallReceiver().onReceive(
            context,
            Intent(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
                .putExtra(TelephonyManager.EXTRA_STATE, state)
                .putExtra(TelephonyManager.EXTRA_INCOMING_NUMBER, number),
        )
        val recent = { EmergencyCallMemory.isWithin(context, 240, System.currentTimeMillis()) }
        EmergencyCallMemory.clear(context)

        state(TelephonyManager.EXTRA_STATE_RINGING, "911")
        state(TelephonyManager.EXTRA_STATE_OFFHOOK, "911")
        state(TelephonyManager.EXTRA_STATE_IDLE, "911")
        assertFalse("a call in that shows 911 is a faked number", recent())

        state(TelephonyManager.EXTRA_STATE_OFFHOOK, "911")
        assertTrue(recent())
        EmergencyCallMemory.clear(context)
    }

    @Test
    fun `Call instead hangs up and opens the dialer at the trusted person's number`() {
        answer(STRANGER)
        val activity =
            Robolectric
                .buildActivity(
                    CallInsteadActivity::class.java,
                    Intent(context, CallInsteadActivity::class.java).putExtra(CallInsteadActivity.EXTRA_NUMBER, "+15551234567"),
                ).create()
                .get()

        assertEquals(1, calls.endCalls)
        assertTrue(alarms.at.isEmpty())
        val dial = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_DIAL, dial.action)
        assertEquals("tel", dial.data!!.scheme)
        assertEquals("+15551234567", dial.data!!.schemeSpecificPart)
        assertTrue(activity.isFinishing)
    }

    /** The after-call screen opened over the dialer, and the trusted person's number was gone behind it. */
    @Test
    fun `the after-call screen stays away from the call that Call instead ended`() {
        answer(STRANGER)
        callInstead()

        val ended = Intent(TelecomManager.ACTION_POST_CALL).putExtra(TelecomManager.EXTRA_HANDLE, Uri.parse("tel:$STRANGER"))
        val screen = Robolectric.buildActivity(PostCallActivity::class.java, ended).create().get()

        assertTrue(screen.isFinishing)
        assertFalse("only that one call", CallInsteadActivity.takeDialerJustOpened())
    }

    /**
     * #64: dialing while a call is still up puts that call on hold. With a
     * second call ringing the limited call isn't ended, so the dialer stays shut.
     */
    @Test
    fun `Call instead leaves the dialer shut while a second call rings`() {
        answer(STRANGER)
        calls.state = TelephonyManager.CALL_STATE_RINGING
        ShadowToast.reset()

        val activity = callInstead()

        assertEquals(0, calls.endCalls)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertEquals("it says why", context.getString(R.string.call_time_limit_hang_up_first), ShadowToast.getTextOfLatestToast())
        assertTrue(activity.isFinishing)
    }

    /** #64: a hang-up that didn't go through leaves the call up, so the dialer stays shut. */
    @Test
    fun `Call instead leaves the dialer shut when the call can't be ended`() {
        calls.endResult = false
        answer(STRANGER)
        ShadowToast.reset()

        val activity = callInstead()

        assertEquals(1, calls.endCalls)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertEquals("it says why", context.getString(R.string.call_time_limit_hang_up_first), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `Call instead after the call already ended just opens the dialer`() {
        calls.state = TelephonyManager.CALL_STATE_IDLE

        val activity = callInstead()

        assertEquals(0, calls.endCalls)
        assertEquals(Intent.ACTION_DIAL, shadowOf(activity).nextStartedActivity.action)
    }

    @Test
    fun `Call instead with no limited call on the line leaves the dialer shut`() {
        calls.state = TelephonyManager.CALL_STATE_OFFHOOK

        val activity = callInstead()

        assertEquals("a call it doesn't know isn't ended", 0, calls.endCalls)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun `the allow list counts as known even without Contacts access`() {
        val fixture = IsolatedRepositoryFixture(context)
        SpamRepository.replaceInstanceForTests(fixture.repository)
        try {
            assertTrue(await { fixture.repository.addToWhitelist(FRIEND) })

            assertTrue(await { CallTimeLimit.contactOrAllowListed(context, FRIEND) })
            assertFalse(await { CallTimeLimit.contactOrAllowListed(context, STRANGER) })
        } finally {
            SpamRepository.replaceInstanceForTests(null)
            fixture.close()
        }
    }

    private fun answer(number: String?) {
        assertTrue(CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_OFFHOOK, number))
        runBlocking { CallTimeLimit.arm(context) }
    }

    private fun callInstead(): CallInsteadActivity =
        Robolectric
            .buildActivity(
                CallInsteadActivity::class.java,
                Intent(context, CallInsteadActivity::class.java).putExtra(CallInsteadActivity.EXTRA_NUMBER, "+15551234567"),
            ).create()
            .get()

    private fun hangUpByUser() {
        CallTimeLimit.onPhoneState(context, TelephonyManager.EXTRA_STATE_IDLE, null)
    }

    private fun reachWarning() {
        now = alarms.at[CallTimeLimit.ACTION_WARN] ?: (CallTimeLimit.current(context)!!.startedAt + settings.limitMs - 30_000L)
        runBlocking { CallTimeLimit.warn(context) }
    }

    private fun reachLimit() {
        now = CallTimeLimit.current(context)!!.startedAt + settings.limitMs
        runBlocking { CallTimeLimit.end(context) }
    }

    private fun warning(): Notification? = notification(NotificationHelper.CALL_TIME_LIMIT_WARNING_ID)

    /** The card's lines and buttons, top to bottom. */
    private fun texts(view: View): List<String> =
        when (view) {
            is TextView -> listOf(view.text.toString())
            is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
            else -> emptyList()
        }

    private fun button(label: String): Button {
        fun find(view: View): Button? =
            when {
                view is Button && view.text.toString() == label -> view
                view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) }
                else -> null
            }
        return find(CallTimeLimitCard.shownForTests!!) ?: error("no $label button on the card")
    }

    private fun notification(id: Int): Notification? = shadowOf(notificationManager).getNotification(id)

    /** Room and DataStore work off the main thread, with the main looper pumped meanwhile. */
    private fun <T> await(block: suspend () -> T): T {
        val result = CoroutineScope(Dispatchers.IO).async { block() }
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!result.isCompleted) {
            if (System.currentTimeMillis() >= deadline) {
                result.cancel()
                error("didn't finish")
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return runBlocking { result.await() }
    }

    private class FakeAlarms : CallTimeLimit.Alarms {
        val at = mutableMapOf<String, Long>()

        override fun set(
            context: Context,
            action: String,
            atElapsed: Long,
        ) {
            at[action] = atElapsed
        }

        override fun cancel(
            context: Context,
            action: String,
        ) {
            at.remove(action)
        }
    }

    /** A call as the in-call service hands it to [LiveCalls]. */
    private class Line(
        override var state: Int,
        override val outgoing: Boolean,
        override val number: String = "",
    ) : LiveCalls.Line {
        override val emergency = false

        override fun reject() = Unit

        override fun disconnect() = Unit
    }

    private class FakeCalls : CallTimeLimit.CallControl {
        var state: Int? = TelephonyManager.CALL_STATE_OFFHOOK
        var endResult = true
        var endCalls = 0
        var onCallState: () -> Unit = {}

        override fun callState(context: Context): Int? {
            onCallState()
            return state
        }

        override fun endCall(context: Context): Boolean {
            endCalls++
            return endResult
        }
    }

    private companion object {
        const val MINUTE = 60_000L
        const val STRANGER = "+12129460199"
        const val FRIEND = "+12129460198"
        const val TIMEOUT_MS = 10_000L
        val ANN = CallTimeLimitPolicy.TrustedPerson("Ann", "5551234567")
    }
}
