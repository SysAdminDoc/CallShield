package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSubscriptionManager.SubscriptionInfoBuilder

/**
 * #68: "Tell me when a call is on 2G" reads the voice network type once a
 * call is connected, never while it rings (call screening hasn't answered
 * yet), and only with the switch on. A 2G call gets a quiet notice.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class TwoGCallNoticeTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val reads = mutableListOf<String>()
    private val posted = mutableListOf<String>()
    private var switchedOn = true
    private var networkTypes = listOf(TelephonyManager.NETWORK_TYPE_EDGE)

    @Before
    fun setUp() {
        // Unconfined: the receiver's work finishes before onReceive returns.
        TwoGCallNotice.scope = CoroutineScope(Dispatchers.Unconfined)
        TwoGCallNotice.readEnabled = {
            reads += "switch"
            switchedOn
        }
        TwoGCallNotice.readNetworkTypes = {
            reads += "network"
            networkTypes
        }
        TwoGCallNotice.post = {
            posted += "2G"
            true
        }
    }

    @After
    fun tearDown() {
        TwoGCallNotice.reset()
    }

    @Test
    fun `GSM, GPRS, EDGE and CDMA 1x are 2G, the rest aren't`() {
        listOf(
            TelephonyManager.NETWORK_TYPE_GSM,
            TelephonyManager.NETWORK_TYPE_GPRS,
            TelephonyManager.NETWORK_TYPE_EDGE,
            TelephonyManager.NETWORK_TYPE_CDMA,
            TelephonyManager.NETWORK_TYPE_1xRTT,
        ).forEach { assertTrue("type $it", TwoGCallNotice.isTwoG(it)) }
        listOf(
            TelephonyManager.NETWORK_TYPE_UNKNOWN,
            TelephonyManager.NETWORK_TYPE_UMTS,
            TelephonyManager.NETWORK_TYPE_HSPA,
            TelephonyManager.NETWORK_TYPE_HSPAP,
            TelephonyManager.NETWORK_TYPE_EVDO_A,
            TelephonyManager.NETWORK_TYPE_LTE,
            TelephonyManager.NETWORK_TYPE_IWLAN,
            TelephonyManager.NETWORK_TYPE_NR,
        ).forEach { assertFalse("type $it", TwoGCallNotice.isTwoG(it)) }
    }

    @Test
    fun `the network is read only once the call is connected, never while it rings`() {
        phoneState(TelephonyManager.EXTRA_STATE_RINGING)
        phoneState(TelephonyManager.EXTRA_STATE_IDLE)
        assertEquals(emptyList<String>(), reads)

        phoneState(TelephonyManager.EXTRA_STATE_OFFHOOK)

        assertEquals(listOf("switch", "network"), reads)
        assertEquals(listOf("2G"), posted)
    }

    @Test
    fun `with the switch off the network type isn't read`() {
        switchedOn = false

        phoneState(TelephonyManager.EXTRA_STATE_OFFHOOK)

        assertEquals(listOf("switch"), reads)
        assertEquals(emptyList<String>(), posted)
    }

    @Test
    fun `a call on LTE, or with no phone access, gets no notice`() =
        runTest {
            networkTypes = listOf(TelephonyManager.NETWORK_TYPE_LTE)
            assertFalse(TwoGCallNotice.checkCall(context))

            networkTypes = emptyList()
            assertFalse(TwoGCallNotice.checkCall(context))

            assertEquals(emptyList<String>(), posted)
        }

    /** Without VoLTE the phone is still on LTE while it dials, and drops to 2G as the call connects. */
    @Test
    fun `a call that drops to 2G a few seconds in still gets its notice, once`() =
        runTest {
            networkTypes = listOf(TelephonyManager.NETWORK_TYPE_LTE)
            var looked = 0
            val check = async { TwoGCallNotice.checkCall(context) { looked++ } }
            runCurrent()
            assertEquals("the receiver is let go after the first look", 1, looked)
            assertEquals(emptyList<String>(), posted)

            networkTypes = listOf(TelephonyManager.NETWORK_TYPE_EDGE)
            advanceTimeBy(TwoGCallNotice.LATER_LOOKS_MS.first() + 1)

            assertEquals(listOf("2G"), posted)
            assertTrue(check.await())
            assertEquals(listOf("2G"), posted)
        }

    @Test
    fun `without the phone permission the type isn't read at all`() =
        runTest {
            readTheRealNetwork()
            val phone = shadowOf(context.getSystemService(TelephonyManager::class.java))
            phone.setVoiceNetworkType(TelephonyManager.NETWORK_TYPE_GSM)
            phone.setCallState(TelephonyManager.CALL_STATE_OFFHOOK)

            assertFalse(TwoGCallNotice.checkCall(context))

            shadowOf(context as Application).grantPermissions(Manifest.permission.READ_PHONE_STATE)
            assertTrue(TwoGCallNotice.checkCall(context))
            assertEquals(listOf("2G"), posted)
        }

    @Test
    fun `with two SIMs the one the call is on is read, not the default one`() =
        runTest {
            readTheRealNetwork()
            shadowOf(context as Application).grantPermissions(Manifest.permission.READ_PHONE_STATE)
            val idle = sim(TelephonyManager.NETWORK_TYPE_GSM, TelephonyManager.CALL_STATE_IDLE)
            val inCall = sim(TelephonyManager.NETWORK_TYPE_LTE, TelephonyManager.CALL_STATE_OFFHOOK)
            val phone = shadowOf(context.getSystemService(TelephonyManager::class.java))
            phone.setTelephonyManagerForSubscriptionId(1, idle)
            phone.setTelephonyManagerForSubscriptionId(2, inCall)
            val sims = (1..2).map { subscription(it) }
            shadowOf(context.getSystemService(SubscriptionManager::class.java)).setActiveSubscriptionInfos(*sims.toTypedArray())

            assertFalse("the idle SIM is on 2G, the call isn't", TwoGCallNotice.checkCall(context))

            shadowOf(inCall).setVoiceNetworkType(TelephonyManager.NETWORK_TYPE_GSM)
            shadowOf(idle).setVoiceNetworkType(TelephonyManager.NETWORK_TYPE_LTE)
            assertTrue(TwoGCallNotice.checkCall(context))
        }

    /** Android 11 can't say which SIM a call is on, so it only speaks up when no SIM could be on anything better. */
    @Test
    @Config(sdk = [30])
    fun `before Android 12 a 2G SIM beside one on LTE gets no notice`() =
        runTest {
            readTheRealNetwork()
            shadowOf(context as Application).grantPermissions(Manifest.permission.READ_PHONE_STATE)
            val phone = shadowOf(context.getSystemService(TelephonyManager::class.java))
            // The default SIM is the one on 2G.
            phone.setVoiceNetworkType(TelephonyManager.NETWORK_TYPE_GSM)
            phone.setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
            val other = sim(TelephonyManager.NETWORK_TYPE_LTE, TelephonyManager.CALL_STATE_IDLE)
            phone.setTelephonyManagerForSubscriptionId(1, sim(TelephonyManager.NETWORK_TYPE_GSM, TelephonyManager.CALL_STATE_IDLE))
            phone.setTelephonyManagerForSubscriptionId(2, other)
            val sims = (1..2).map { subscription(it) }
            shadowOf(context.getSystemService(SubscriptionManager::class.java)).setActiveSubscriptionInfos(*sims.toTypedArray())

            assertFalse("the call may be on the LTE SIM", TwoGCallNotice.checkCall(context))

            shadowOf(other).setVoiceNetworkType(TelephonyManager.NETWORK_TYPE_UNKNOWN)
            assertTrue("a SIM with no service can't be carrying it", TwoGCallNotice.checkCall(context))

            phone.setCallState(TelephonyManager.CALL_STATE_IDLE)
            assertFalse("the call is over", TwoGCallNotice.checkCall(context))
        }

    @Test
    fun `the notice is quiet, on its own channel, and says the call is on 2G`() {
        TwoGCallNotice.post = NotificationHelper::showTwoGCall
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        NotificationHelper.createChannels(context)
        networkTypes = listOf(TelephonyManager.NETWORK_TYPE_GSM)

        assertTrue(runBlocking { TwoGCallNotice.checkCall(context) })

        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = manager.getNotificationChannel(NotificationHelper.CHANNEL_TWO_G_CALL)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertNull(channel.sound)
        assertFalse(channel.shouldVibrate())
        val notification = shadowOf(manager).getNotification(NotificationHelper.TWO_G_CALL_NOTIFICATION_ID)
        assertEquals(NotificationHelper.CHANNEL_TWO_G_CALL, notification.channelId)
        assertEquals("This call is on 2G", notification.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    }

    /** The seam put back, so the phone's own state decides; only the notice stays a stand-in. */
    private fun readTheRealNetwork() {
        TwoGCallNotice.reset()
        TwoGCallNotice.readEnabled = { true }
        TwoGCallNotice.post = {
            posted += "2G"
            true
        }
    }

    private fun subscription(id: Int) =
        SubscriptionInfoBuilder
            .newBuilder()
            .setId(id)
            .setSimSlotIndex(id - 1)
            .buildSubscriptionInfo()

    private fun sim(
        networkType: Int,
        callState: Int,
    ): TelephonyManager {
        val line: TelephonyManager = Shadow.newInstanceOf(TelephonyManager::class.java)
        shadowOf(line).setVoiceNetworkType(networkType)
        shadowOf(line).setCallState(callState)
        return line
    }

    private fun phoneState(state: String) {
        val intent = Intent(TelephonyManager.ACTION_PHONE_STATE_CHANGED).putExtra(TelephonyManager.EXTRA_STATE, state)
        AnswerHangUpReceiver().onReceive(context, intent)
    }
}
