package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.os.Looper
import android.os.PowerManager
import android.telecom.Call
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.view.View
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.OutgoingRiskWarning
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowSubscriptionManager.SubscriptionInfoBuilder
import org.robolectric.shadows.ShadowWindowManagerImpl
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

/**
 * On a dual-SIM phone the default manager's first call-state report is the
 * default SIM's own state. A call ringing on the other SIM reads IDLE there,
 * which used to close its overlay the moment it opened, so the overlay
 * watches each SIM and closes once every one of them is idle.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallerIdOverlayLineTest {
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val phone = application.getSystemService(TelephonyManager::class.java)
    private val subscriptions = application.getSystemService(SubscriptionManager::class.java)
    private val simOne: TelephonyManager = Shadow.newInstanceOf(TelephonyManager::class.java)
    private val simTwo: TelephonyManager = Shadow.newInstanceOf(TelephonyManager::class.java)
    private lateinit var controller: ServiceController<CallerIdOverlayService>
    private var startId = 0

    @Before
    fun setUp() {
        ShadowSettings.setCanDrawOverlays(true)
        shadowOf(application).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        shadowOf(phone).setTelephonyManagerForSubscriptionId(1, simOne)
        shadowOf(phone).setTelephonyManagerForSubscriptionId(2, simTwo)
        // The default SIM is idle, as it is while a call rings on the other one.
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_IDLE)
        controller = Robolectric.buildService(CallerIdOverlayService::class.java).create()
    }

    @After
    fun tearDown() {
        controller.destroy()
        LiveCalls.connected(false)
    }

    @Test
    fun `a call on the second SIM keeps its overlay until the call ends`() {
        assertSecondSimCallKeepsOverlay()
    }

    @Test
    @Config(sdk = [30])
    fun `before Android 12 a call on the second SIM keeps its overlay until the call ends`() {
        assertSecondSimCallKeepsOverlay()
    }

    @Test
    fun `a call on the first SIM of a dual-SIM phone closes when it ends`() {
        activeSims(2)
        shadowOf(simOne).setCallState(TelephonyManager.CALL_STATE_RINGING)
        shadowOf(simTwo).setCallState(TelephonyManager.CALL_STATE_IDLE)
        openIncoming()
        assertEquals(1, overlayViews().size)

        shadowOf(simOne).setCallState(TelephonyManager.CALL_STATE_IDLE)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(overlayViews().isEmpty())
    }

    @Test
    fun `a dual-SIM call that ended before the overlay opened closes it at once`() {
        activeSims(2)
        shadowOf(simOne).setCallState(TelephonyManager.CALL_STATE_IDLE)
        shadowOf(simTwo).setCallState(TelephonyManager.CALL_STATE_IDLE)

        openIncoming()

        assertTrue(overlayViews().isEmpty())
    }

    @Test
    fun `an outgoing warning for a call on the second SIM closes when that call ends`() {
        activeSims(2)
        shadowOf(simOne).setCallState(TelephonyManager.CALL_STATE_IDLE)
        shadowOf(simTwo).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        val warning = CallerIdOverlayService.outgoingRiskIntent(application, OutgoingRiskWarning(CALLER, "invalid_format", 80))
        controller.get().onStartCommand(warning, 0, ++startId)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, overlayViews().size)

        shadowOf(simTwo).setCallState(TelephonyManager.CALL_STATE_IDLE)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(overlayViews().isEmpty())
    }

    @Test
    fun `an outgoing warning shown while both SIMs still read idle waits for the call`() {
        activeSims(2)
        shadowOf(simOne).setCallState(TelephonyManager.CALL_STATE_IDLE)
        shadowOf(simTwo).setCallState(TelephonyManager.CALL_STATE_IDLE)
        val warning = CallerIdOverlayService.outgoingRiskIntent(application, OutgoingRiskWarning(CALLER, "invalid_format", 80))
        controller.get().onStartCommand(warning, 0, ++startId)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, overlayViews().size)

        shadowOf(simTwo).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, overlayViews().size)

        shadowOf(simTwo).setCallState(TelephonyManager.CALL_STATE_IDLE)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(overlayViews().isEmpty())
    }

    @Test
    fun `each SIM's watcher goes when a new overlay replaces it and when the call ends`() {
        activeSims(2)
        shadowOf(simOne).setCallState(TelephonyManager.CALL_STATE_IDLE)
        shadowOf(simTwo).setCallState(TelephonyManager.CALL_STATE_RINGING)
        openIncoming()
        openIncoming()
        assertEquals(listOf(1, 1), listOf(watchers(simOne), watchers(simTwo)))

        shadowOf(simTwo).setCallState(TelephonyManager.CALL_STATE_IDLE)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(overlayViews().isEmpty())
        assertEquals(listOf(0, 0), listOf(watchers(simOne), watchers(simTwo)))
    }

    @Test
    fun `with one SIM an idle first report still closes the overlay`() {
        activeSims(1)

        openIncoming()

        assertTrue(overlayViews().isEmpty())
    }

    /** #53: the question is no help if the popup is gone before the call is answered. */
    @Test
    fun `a question to ask stays while the phone rings and a minute into the call`() {
        activeSims(1)
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_RINGING)
        CallerIdOverlayService.startIncoming(application, CALLER, 0, "", identity = CallerOverlayIdentity(name = "Rosa", reminder = "What's the dog's name?"))
        deliverNextStart()

        idleFor(3 * CallerIdOverlayService.QUESTION_LINGER_MS)
        assertEquals("still ringing", 1, overlayViews().size)

        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        idleFor(CallerIdOverlayService.QUESTION_LINGER_MS - 1_000L)
        assertEquals("answered", 1, overlayViews().size)

        idleFor(2_000L)
        assertTrue("a minute after the answer", overlayViews().isEmpty())
    }

    @Test
    fun `a question goes as soon as the call ends`() {
        activeSims(1)
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_RINGING)
        CallerIdOverlayService.startIncoming(application, CALLER, 0, "", identity = CallerOverlayIdentity(name = "Rosa", reminder = "What's the dog's name?"))
        deliverNextStart()

        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_IDLE)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(overlayViews().isEmpty())
    }

    /** A caller watching a shared screen could read the answer they're about to be asked for. */
    @Test
    fun `a popup with a question or a private name stays out of screen sharing`() {
        activeSims(1)
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_RINGING)
        openQuestion()
        assertTrue("question", popupIsSecure())

        CallerIdOverlayService.startIncoming(application, CALLER, 0, "", identity = CallerOverlayIdentity(name = "Rosa"))
        deliverNextStart()
        assertTrue("private name", popupIsSecure())
    }

    @Test
    fun `a popup with nothing private on it can be captured`() {
        activeSims(1)
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_RINGING)
        openIncoming()
        assertFalse("incoming", popupIsSecure())

        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        val warning = CallerIdOverlayService.outgoingRiskIntent(application, OutgoingRiskWarning(CALLER, "invalid_format", 80))
        controller.get().onStartCommand(warning, 0, ++startId)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("warning about a number being called", popupIsSecure())
    }

    /** The other SIM's call kept the question on screen for a minute after this caller had gone. */
    @Test
    fun `a question goes when its own call ends though the other SIM is in a call`() {
        activeSims(2)
        shadowOf(simOne).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        shadowOf(simTwo).setCallState(TelephonyManager.CALL_STATE_RINGING)
        openQuestion()

        idleFor(2 * CallerIdOverlayService.QUESTION_LINGER_MS)
        assertEquals("still ringing", 1, overlayViews().size)

        shadowOf(simTwo).setCallState(TelephonyManager.CALL_STATE_IDLE)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(overlayViews().isEmpty())
    }

    /** Call waiting on one SIM: turning the second call down reads off hook, the same as answering it. */
    @Test
    fun `a question goes when a waiting call is turned down, and stays when it's answered`() {
        LiveCalls.connected(true)
        activeSims(1)
        LiveCalls.added(application, line("2025550199", Call.STATE_ACTIVE))
        val waiting = line("(202) 555-0142", Call.STATE_RINGING)
        LiveCalls.added(application, waiting)
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_RINGING)
        openQuestion()

        waiting.state = Call.STATE_ACTIVE
        LiveCalls.stateChanged(application, waiting)
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        idleFor(5_000L)
        assertEquals("answered", 1, overlayViews().size)

        waiting.state = Call.STATE_RINGING
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_RINGING)
        shadowOf(Looper.getMainLooper()).idle()
        waiting.state = Call.STATE_DISCONNECTED
        LiveCalls.stateChanged(application, waiting)
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        idleFor(2_000L)

        assertTrue("turned down", overlayViews().isEmpty())
    }

    /** The other call keeps the line off hook, so nothing but the call list says this one is over. */
    @Test
    fun `a question goes when an answered waiting call ends while the first call goes on`() {
        LiveCalls.connected(true)
        activeSims(1)
        LiveCalls.added(application, line("2025550199", Call.STATE_ACTIVE))
        val waiting = line("(202) 555-0142", Call.STATE_RINGING)
        LiveCalls.added(application, waiting)
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_RINGING)
        openQuestion()
        waiting.state = Call.STATE_ACTIVE
        LiveCalls.stateChanged(application, waiting)
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        idleFor(10_000L)
        assertEquals("answered", 1, overlayViews().size)

        waiting.state = Call.STATE_DISCONNECTED
        LiveCalls.stateChanged(application, waiting)
        idleFor(2_000L)

        assertTrue("ended", overlayViews().isEmpty())
    }

    /** One caller with no number left the call list unsure of the other, so only the timer closed the popup. */
    @Test
    fun `a question goes when its waiting call ends though the first caller hides their number`() {
        LiveCalls.connected(true)
        activeSims(1)
        LiveCalls.added(application, line("", Call.STATE_ACTIVE))
        val waiting = line("(202) 555-0142", Call.STATE_RINGING)
        LiveCalls.added(application, waiting)
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_RINGING)
        openQuestion()
        waiting.state = Call.STATE_ACTIVE
        LiveCalls.stateChanged(application, waiting)
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        idleFor(10_000L)
        assertEquals("answered", 1, overlayViews().size)

        LiveCalls.removed(waiting)
        idleFor(2_000L)

        assertTrue("ended", overlayViews().isEmpty())
    }

    /** Every extra call on the line gave the question another minute. */
    @Test
    fun `another call ringing after the answer doesn't start the question's minute over`() {
        activeSims(1)
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_RINGING)
        openQuestion()
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        idleFor(CallerIdOverlayService.QUESTION_LINGER_MS - 10_000L)

        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_RINGING)
        idleFor(2_000L)
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        idleFor(7_000L)
        assertEquals("still inside the minute", 1, overlayViews().size)

        idleFor(2_000L)
        assertTrue("a minute after the answer", overlayViews().isEmpty())
    }

    /** Nothing says when the call ends without it, so a minute could outlast the caller by a minute. */
    @Test
    fun `without the phone permission a question goes after 20 seconds like any popup`() {
        shadowOf(application).denyPermissions(Manifest.permission.READ_PHONE_STATE)
        openQuestion()
        assertEquals(1, overlayViews().size)

        idleFor(21_000L)

        assertTrue(overlayViews().isEmpty())
    }

    @Test
    fun `a popup with no question still goes after 20 seconds`() {
        activeSims(1)
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_RINGING)
        openIncoming()
        assertEquals(1, overlayViews().size)

        idleFor(21_000L)

        assertTrue(overlayViews().isEmpty())
    }

    /** The dialer's banner is drawn over the popup, so a tap meant for Block landed on Decline. */
    @Test
    fun `on a phone in use the popup starts under the incoming call banner until the answer`() {
        activeSims(1)
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_RINGING)
        openIncoming()
        assertTrue("starts at ${popupTop()}", popupTop() >= MEASURED_BANNER_BOTTOM)

        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, popupTop())
    }

    @Test
    fun `over the full call screen the popup stays at the top`() {
        activeSims(1)
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_RINGING)
        val keyguard = shadowOf(application.getSystemService(KeyguardManager::class.java))
        keyguard.setKeyguardLocked(true)
        openIncoming()
        assertEquals("locked", 0, popupTop())

        keyguard.setKeyguardLocked(false)
        shadowOf(application.getSystemService(PowerManager::class.java)).turnScreenOn(false)
        openIncoming()
        assertEquals("asleep with no lock", 0, popupTop())
    }

    /** A placed call has the call screen up and no banner. */
    @Test
    fun `a warning about a number being called stays at the top`() {
        activeSims(1)
        shadowOf(phone).setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        val warning = CallerIdOverlayService.outgoingRiskIntent(application, OutgoingRiskWarning(CALLER, "invalid_format", 80))
        controller.get().onStartCommand(warning, 0, ++startId)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, popupTop())
    }

    private fun popupIsSecure(): Boolean = (overlayViews().single().layoutParams as WindowManager.LayoutParams).flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    private fun popupTop(): Int = (overlayViews().single().layoutParams as WindowManager.LayoutParams).y

    private fun assertSecondSimCallKeepsOverlay() {
        activeSims(2)
        shadowOf(simOne).setCallState(TelephonyManager.CALL_STATE_IDLE)
        shadowOf(simTwo).setCallState(TelephonyManager.CALL_STATE_RINGING)

        openIncoming()
        assertEquals(1, overlayViews().size)

        shadowOf(simTwo).setCallState(TelephonyManager.CALL_STATE_IDLE)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(overlayViews().isEmpty())
    }

    private fun activeSims(count: Int) {
        val sims =
            (1..count).map {
                SubscriptionInfoBuilder
                    .newBuilder()
                    .setId(it)
                    .setSimSlotIndex(it - 1)
                    .buildSubscriptionInfo()
            }
        shadowOf(subscriptions).setActiveSubscriptionInfos(*sims.toTypedArray())
    }

    private fun openIncoming() {
        CallerIdOverlayService.startIncoming(application, CALLER, 40, "invalid_format")
        deliverNextStart()
    }

    private fun openQuestion() {
        CallerIdOverlayService.startIncoming(application, CALLER, 0, "", identity = CallerOverlayIdentity(name = "Rosa", reminder = "What's the dog's name?"))
        deliverNextStart()
    }

    private class FakeLine(
        override val number: String,
        override var state: Int,
    ) : LiveCalls.Line {
        override val outgoing = false
        override val emergency = false

        override fun reject() = Unit

        override fun disconnect() = Unit
    }

    private fun line(
        number: String,
        state: Int,
    ) = FakeLine(number, state)

    private fun idleFor(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun deliverNextStart() {
        val intent = shadowOf(application).nextStartedService ?: error("no service start was sent")
        controller.get().onStartCommand(intent, 0, ++startId)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun watchers(sim: TelephonyManager): Int = ReflectionHelpers.getField<List<*>>(shadowOf(sim), "telephonyCallbackRegistrations").size

    private fun overlayViews(): List<View> = Shadow.extract<ShadowWindowManagerImpl>(controller.get().getSystemService(WindowManager::class.java)).views

    private companion object {
        const val CALLER = "+12025550142"

        /** Google's dialer on Android 17 at the usual text size, in dp. The tests run at one pixel per dp. */
        const val MEASURED_BANNER_BOTTOM = 160
    }
}
