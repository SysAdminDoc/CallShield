package com.sysadmindoc.callshield.ui.screens.settings

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSubscriptionManager.SubscriptionInfoBuilder

/**
 * Ring time and voicemail (#65): the carrier codes and what each button hands
 * the phone app. The app only ever opens the dialer; it never places the call.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class RingTimeRowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val application = context as Application

    @Test
    fun `the longest ring forwards to the full voicemail number only`() {
        assertEquals("**61*+18056377243*11*30#", RingTimeCodes.longestRing("+1 (805) 637-7243"))
        assertEquals("**61*79168960900*11*30#", RingTimeCodes.longestRing("79168960900"))
        listOf(null, "", "*86", "123", "sip:vm@example.com", "+1805637724*21").forEach {
            assertNull("$it", RingTimeCodes.longestRing(it))
        }
    }

    @Test
    fun `a code's star and hash reach the phone app whole`() {
        val intent = RingTimeCodes.dial(RingTimeCodes.CHECK)

        assertEquals(Intent.ACTION_DIAL, intent.action)
        assertEquals("*#61#", intent.data?.schemeSpecificPart)
        assertEquals("*#61#", Uri.parse(intent.dataString).schemeSpecificPart)
    }

    @Test
    fun `each button opens the dialer with its code`() {
        sims(sim(1, 0))
        voicemail("+18056377243")
        open()

        val codes =
            listOf(RING_TIME_CHECK_TAG, RING_TIME_LONGEST_TAG, RING_TIME_STOP_TAG, RING_TIME_RESTORE_TAG).map { tag ->
                composeRule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitForIdle()
                val started = shadowOf(application).nextStartedActivity
                assertEquals(Intent.ACTION_DIAL, started.action)
                started.data?.schemeSpecificPart
            }

        assertEquals(listOf("*#61#", "**61*+18056377243*11*30#", "#004#", "*004#"), codes)
    }

    @Test
    fun `two SIMs hide the button that needs a voicemail number`() {
        sims(sim(1, 0), sim(2, 1))
        voicemail("+18056377243")
        open()

        assertLongestRingHidden()
    }

    @Test
    fun `without the phone permission that button is hidden too`() {
        voicemail("+18056377243")
        open()

        assertLongestRingHidden()
    }

    private fun assertLongestRingHidden() {
        assertTrue(composeRule.onAllNodes(hasTestTag(RING_TIME_LONGEST_TAG)).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag(RING_TIME_STOP_TAG).assertExists()
    }

    private fun open() {
        composeRule.setContent { CallShieldTheme { Column { RingTimeRow() } } }
        composeRule.onNodeWithTag(SETTINGS_RING_TIME_TAG).performClick()
        composeRule.waitForIdle()
    }

    private fun sims(vararg infos: SubscriptionInfo) {
        shadowOf(application).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        shadowOf(context.getSystemService(SubscriptionManager::class.java)).setActiveSubscriptionInfos(*infos)
    }

    private fun voicemail(number: String) {
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setVoiceMailNumber(number)
    }

    private fun sim(
        id: Int,
        slot: Int,
    ): SubscriptionInfo =
        SubscriptionInfoBuilder
            .newBuilder()
            .setId(id)
            .setSimSlotIndex(slot)
            .setDisplayName("SIM $id")
            .buildSubscriptionInfo()
}
