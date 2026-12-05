package com.sysadmindoc.callshield.data

import android.content.Context
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Before 8 or 7 plus ten digits read as +7 on a Russian phone, a number
 * libphonenumber rejects (here the unassigned 200 code) was saved exactly as
 * typed. Those rows have to keep matching the call, which now arrives and
 * looks up as +7.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RussianLegacyRowsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture

    @Before
    fun setUp() {
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso("ru")
        fixture = IsolatedRepositoryFixture(context)
    }

    @After
    fun tearDown() {
        fixture.close()
        PhoneIdentityCanonicalizer.resetCacheForTests()
    }

    @Test
    fun `a block saved as 8 and ten digits still blocks the call`() =
        runBlocking {
            fixture.dao.insertNumbers(listOf(userBlock("82001234567")))

            assertEquals("user_blocklist", fixture.repository.isSpam("+72001234567").matchSource)
            assertEquals("user_blocklist", fixture.repository.isSpam("8 (200) 123-45-67").matchSource)
        }

    @Test
    fun `a block saved as 7 and ten digits still blocks the call`() =
        runBlocking {
            fixture.dao.insertNumbers(listOf(userBlock("72001234567")))

            assertEquals("user_blocklist", fixture.repository.isSpam("+72001234567").matchSource)
        }

    @Test
    fun `an allow saved as 8 and ten digits still wins over a database match`() =
        runBlocking {
            fixture.dao.insertNumbers(listOf(SpamNumber(number = "+72001234567", type = "robocall", reports = 9, source = "github")))
            fixture.dao.insertWhitelistEntry(WhitelistEntry(number = "82001234567"))

            val result = fixture.repository.isSpam("+72001234567")

            assertFalse(result.isSpam)
            assertEquals("manual_whitelist", result.matchSource)
        }

    @Test
    fun `unblocking the new spelling removes the old row`() =
        runBlocking {
            fixture.dao.insertNumbers(listOf(userBlock("82001234567")))

            fixture.repository.unblockByNumber("8 (200) 123-45-67")

            assertNull(fixture.dao.findByNumber("82001234567"))
            assertNotEquals("user_blocklist", fixture.repository.isSpam("+72001234567").matchSource)
        }

    @Test
    fun `only numbers libphonenumber rejects get the old spellings`() {
        assertEquals(listOf("+72001234567", "82001234567", "72001234567"), fixture.repository.lookupForms("+72001234567"))
        // A valid number was always stored as +7, so it costs no extra lookups.
        assertEquals(listOf("+78619913378"), fixture.repository.lookupForms("+78619913378"))
    }

    private fun userBlock(number: String) = SpamNumber(number = number, type = "spam", source = "user", isUserBlocked = true)
}
