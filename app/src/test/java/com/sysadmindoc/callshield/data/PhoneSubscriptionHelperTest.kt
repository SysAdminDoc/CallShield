package com.sysadmindoc.callshield.data

import android.Manifest
import android.app.Application
import android.content.Context
import android.provider.CallLog
import android.telephony.SubscriptionManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.ui.screens.recent.CallLogEntry
import com.sysadmindoc.callshield.ui.screens.recent.recentCallsWithVerdicts
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSubscriptionManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhoneSubscriptionHelperTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val subscriptionManager: SubscriptionManager = context.getSystemService(SubscriptionManager::class.java)

    @Test
    fun `single SIM returns no multi-SIM badges and hides row badges`() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        val sim1 =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(1)
                .setSimSlotIndex(0)
                .setDisplayName("T-Mobile")
                .setNumber("+12125554821")
                .setIccId("8901260123456789012")
                .buildSubscriptionInfo()
        shadowOf(subscriptionManager).setActiveSubscriptionInfos(sim1)

        val active = PhoneSubscriptionHelper.activeSubscriptions(context)
        assertEquals(1, active.size)
        assertEquals("T-Mobile · 4821", active.single().badgeLabel)
        assertTrue(PhoneSubscriptionHelper.multiSimBadges(context).isEmpty())
        assertNull(PhoneSubscriptionHelper.badgeForPhoneAccountId("1", active))
    }

    @Test
    fun `dual SIM shows carrier name plus last-4 digits when line numbers are exposed`() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        val sim2 =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(20)
                .setSimSlotIndex(1)
                .setDisplayName("Verizon")
                .setNumber("+1 (415) 555-9034")
                .setIccId("89148000001234567890")
                .buildSubscriptionInfo()
        val sim1 =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(10)
                .setSimSlotIndex(0)
                .setDisplayName("T-Mobile")
                .setNumber("+12125554821")
                .setIccId("89012601234567890123")
                .buildSubscriptionInfo()
        // Intentionally out of slot order to verify sorting by slot index.
        shadowOf(subscriptionManager).setActiveSubscriptionInfos(sim2, sim1)

        val badges = PhoneSubscriptionHelper.multiSimBadges(context)
        assertEquals(listOf("T-Mobile · 4821", "Verizon · 9034"), badges.map { it.badgeLabel })
        assertEquals("T-Mobile · 4821", PhoneSubscriptionHelper.badgeForPhoneAccountId("10", badges))
        assertEquals("Verizon · 9034", PhoneSubscriptionHelper.badgeForPhoneAccountId("20", badges))
    }

    @Test
    fun `dual SIM falls back to carrier name or SIM slot when line numbers are redacted`() {
        val redactedCarrier =
            SimSubscriptionSummary(
                subscriptionId = 1,
                slotIndex = 0,
                carrierLabel = "AT&T",
                last4Digits = null,
            )
        val redactedNoCarrier =
            SimSubscriptionSummary(
                subscriptionId = 2,
                slotIndex = 1,
                carrierLabel = "",
                last4Digits = null,
            )
        val slotWithDigits =
            SimSubscriptionSummary(
                subscriptionId = 3,
                slotIndex = 2,
                carrierLabel = null,
                last4Digits = "7712",
            )

        assertEquals("AT&T", redactedCarrier.badgeLabel)
        assertEquals("SIM 2", redactedNoCarrier.badgeLabel)
        assertEquals("SIM 3 · 7712", slotWithDigits.badgeLabel)
        assertNull(PhoneSubscriptionHelper.extractLast4(""))
        assertNull(PhoneSubscriptionHelper.extractLast4("123"))
        assertEquals("7712", PhoneSubscriptionHelper.extractLast4("+44 7700 907712"))
    }

    @Test
    fun `badgeForPhoneAccountId matches subscriptionId, iccId, and OEM iccId prefix variants`() {
        val sims =
            listOf(
                SimSubscriptionSummary(
                    subscriptionId = 3,
                    slotIndex = 0,
                    carrierLabel = "Mint",
                    last4Digits = "1122",
                    iccId = "8901240123456789012",
                ),
                SimSubscriptionSummary(
                    subscriptionId = 4,
                    slotIndex = 1,
                    carrierLabel = "Google Fi",
                    last4Digits = "3344",
                    iccId = "8901260987654321098",
                ),
            )

        assertEquals("Mint · 1122", PhoneSubscriptionHelper.badgeForPhoneAccountId("3", sims))
        assertEquals("Google Fi · 3344", PhoneSubscriptionHelper.badgeForPhoneAccountId("8901260987654321098", sims))
        assertEquals("Mint · 1122", PhoneSubscriptionHelper.badgeForPhoneAccountId("8901240123456789012F", sims))
        assertNull(PhoneSubscriptionHelper.badgeForPhoneAccountId("999", sims))
        assertNull(PhoneSubscriptionHelper.badgeForPhoneAccountId("", sims))
        assertNull(PhoneSubscriptionHelper.badgeForPhoneAccountId(null, sims))
    }

    @Test
    fun `activeSubscriptions returns empty list gracefully when no SIMs are active`() {
        shadowOf(subscriptionManager).setActiveSubscriptionInfos()

        assertTrue(PhoneSubscriptionHelper.activeSubscriptions(context).isEmpty())
        assertTrue(PhoneSubscriptionHelper.multiSimBadges(context).isEmpty())
    }

    @Test
    fun `recentCallsWithVerdicts propagates simBadge from CallLogEntry to RecentCall`() {
        val fixture = IsolatedRepositoryFixture(context)
        try {
            val entries =
                listOf(
                    CallLogEntry(
                        number = "+12125550199",
                        type = CallLog.Calls.INCOMING_TYPE,
                        date = 1_750_000_000_000L,
                        duration = 42,
                        simBadge = "T-Mobile · 4821",
                    ),
                )
            val calls = runBlocking { recentCallsWithVerdicts(fixture.repository, entries) }
            assertEquals(1, calls.size)
            assertEquals("T-Mobile · 4821", calls.single().simBadge)
        } finally {
            fixture.close()
        }
    }
}
