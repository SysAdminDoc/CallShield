package com.sysadmindoc.callshield.data.checker

import android.content.Context
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.RegulatoryPrefix
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RegulatoryCheckerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun ctx(
        number: String,
        prefs: androidx.datastore.preferences.core.Preferences = emptyPreferences(),
    ) = CheckContext(appContext = context, number = number, realtimeCall = true, prefs = prefs)

    @Test
    fun `Spain 400 blocks when enabled`() =
        runBlocking {
            val result =
                RegulatoryPrefixChecker().check(
                    ctx("+34400123456", preferencesOf(SpamRepository.KEY_REG_SPAIN_400 to true)),
                )
            assertNotNull(result)
            assertEquals("regulatory_prefix", result!!.matchSource)
        }

    @Test
    fun `Spain 400 passes when disabled`() =
        runBlocking {
            assertNull(
                RegulatoryPrefixChecker().check(
                    ctx("+34400123456", preferencesOf(SpamRepository.KEY_REG_SPAIN_400 to false)),
                ),
            )
        }

    @Test
    fun `Spain non-400 number passes`() =
        runBlocking {
            assertNull(
                RegulatoryPrefixChecker().check(
                    ctx("+34612345678", preferencesOf(SpamRepository.KEY_REG_SPAIN_400 to true)),
                ),
            )
        }

    @Test
    fun `India 140 blocks when enabled`() =
        runBlocking {
            val result =
                RegulatoryPrefixChecker().check(
                    ctx("+911401234567", preferencesOf(SpamRepository.KEY_REG_INDIA_140 to true)),
                )
            assertNotNull(result)
            assertEquals("regulatory_prefix", result!!.matchSource)
        }

    @Test
    fun `India 140 passes when disabled`() =
        runBlocking {
            assertNull(
                RegulatoryPrefixChecker().check(
                    ctx("+911401234567", preferencesOf(SpamRepository.KEY_REG_INDIA_140 to false)),
                ),
            )
        }

    @Test
    fun `Brazil 0303 blocks when enabled`() =
        runBlocking {
            // E.164 drops the national trunk 0, so 0303 123 4567 is +55 303 123 4567.
            val result =
                RegulatoryPrefixChecker().check(
                    ctx("+553031234567", preferencesOf(SpamRepository.KEY_REG_BRAZIL_0303 to true)),
                )
            assertNotNull(result)
            assertEquals("regulatory_prefix", result!!.matchSource)
            assertEquals(BlockReasonCode.REGULATORY_PREFIX, result.reasonCode)
            assertEquals("telemarketer", result.type)
        }

    @Test
    fun `Brazil 0303 passes when disabled`() =
        runBlocking {
            assertNull(
                RegulatoryPrefixChecker().check(
                    ctx("+553031234567", preferencesOf(SpamRepository.KEY_REG_BRAZIL_0303 to false)),
                ),
            )
        }

    @Test
    fun `a number Android left in national form still matches its range`() =
        runBlocking {
            val allOn =
                preferencesOf(
                    SpamRepository.KEY_REG_SPAIN_400 to true,
                    SpamRepository.KEY_REG_INDIA_140 to true,
                    SpamRepository.KEY_REG_BRAZIL_0303 to true,
                )
            assertNotNull(RegulatoryPrefixChecker(homeRegion = { "ES" }).check(ctx("400123456", allOn)))
            assertNotNull(RegulatoryPrefixChecker(homeRegion = { "IN" }).check(ctx("1401234567", allOn)))
            assertNotNull(RegulatoryPrefixChecker(homeRegion = { "BR" }).check(ctx("03031234567", allOn)))
            // Same leading digits at another length are some other number.
            assertNull(RegulatoryPrefixChecker(homeRegion = { "ES" }).check(ctx("4001234567", allOn)))
            assertNull(RegulatoryPrefixChecker(homeRegion = { "BR" }).check(ctx("030312345678", allOn)))
        }

    @Test
    fun `a national form only means that country on a phone from that country`() =
        runBlocking {
            val allOn = preferencesOf(*RegulatoryPrefix.entries.map { it.key to true }.toTypedArray())
            val usPhone = { _: Context -> "US" }
            // A malformed caller ID shaped like an Indian bank's must not ring through on a US phone.
            assertNull(RegulatoryAllowChecker(homeRegion = usPhone).check(ctx("1600123456", allOn)))
            assertNull(RegulatoryPrefixChecker(homeRegion = usPhone).check(ctx("400123456", allOn)))
            assertNull(RegulatoryPrefixChecker(homeRegion = { null }).check(ctx("03031234567", allOn)))
            // E.164 needs no home region.
            assertNotNull(RegulatoryAllowChecker(homeRegion = usPhone).check(ctx("+911600123456", allOn)))
        }

    @Test
    fun `nothing runs until a range is turned on`() =
        runBlocking {
            val none = emptyPreferences()
            assertTrue(!RegulatoryPrefixChecker().isEnabled(ctx("+34400123456", none)))
            assertTrue(!RegulatoryAllowChecker().isEnabled(ctx("+911600123456", none)))
            assertTrue(
                RegulatoryPrefixChecker().isEnabled(ctx("+34400123456", preferencesOf(SpamRepository.KEY_REG_SPAIN_400 to true))),
            )
            // The allow's switch doesn't enable the block checker, and the reverse.
            assertTrue(
                !RegulatoryPrefixChecker().isEnabled(
                    ctx("+34400123456", preferencesOf(SpamRepository.KEY_REG_INDIA_1600_ALLOW to true)),
                ),
            )
        }

    @Test
    fun `a range only matches its own country`() =
        runBlocking {
            val allOn =
                preferencesOf(
                    SpamRepository.KEY_REG_SPAIN_400 to true,
                    SpamRepository.KEY_REG_INDIA_140 to true,
                    SpamRepository.KEY_REG_BRAZIL_0303 to true,
                )
            // Hyderabad (+91 40) and a Sao Paulo mobile (+55 11) share digits with the ranges.
            assertNull(RegulatoryPrefixChecker().check(ctx("+914012345678", allOn)))
            assertNull(RegulatoryPrefixChecker().check(ctx("+5511930312345", allOn)))
            assertNull(RegulatoryPrefixChecker().check(ctx("+14001234567", allOn)))
        }

    @Test
    fun `India 1600 allows when enabled`() =
        runBlocking {
            val result =
                RegulatoryAllowChecker().check(
                    ctx("+911600123456", preferencesOf(SpamRepository.KEY_REG_INDIA_1600_ALLOW to true)),
                )
            assertNotNull(result)
            assertEquals("regulatory_allow", result!!.matchSource)
            assertEquals(BlockReasonCode.REGULATORY_ALLOW, result.reasonCode)
            assertTrue(!result.shouldBlock)
            assertNotNull(
                RegulatoryAllowChecker(homeRegion = { "IN" }).check(
                    ctx("1600123456", preferencesOf(SpamRepository.KEY_REG_INDIA_1600_ALLOW to true)),
                ),
            )
        }

    @Test
    fun `India 1600 passes when disabled`() =
        runBlocking {
            assertNull(
                RegulatoryAllowChecker().check(
                    ctx("+911600123456", preferencesOf(SpamRepository.KEY_REG_INDIA_1600_ALLOW to false)),
                ),
            )
        }

    @Test
    fun `India's protected series ring through on an Indian SIM before anyone sets them`() =
        runBlocking {
            val india = RegulatoryAllowChecker(homeRegion = { "IN" })
            assertTrue(india.isEnabled(ctx("+911600123456")))
            assertNotNull(india.check(ctx("+911600123456")))
            assertNotNull(india.check(ctx("+911601123456")))
            assertNotNull(india.check(ctx("1600123456")))
            assertNotNull(india.check(ctx("1601123456")))
            assertNull(india.check(ctx("+911602123456")))
        }

    @Test
    fun `a person's choice beats the default in both directions`() =
        runBlocking {
            val off = preferencesOf(SpamRepository.KEY_REG_INDIA_1601_ALLOW to false)
            assertNull(RegulatoryAllowChecker(homeRegion = { "IN" }).check(ctx("+911601123456", off)))
            assertNotNull(RegulatoryAllowChecker(homeRegion = { "IN" }).check(ctx("+911600123456", off)))

            val on = preferencesOf(SpamRepository.KEY_REG_INDIA_1601_ALLOW to true)
            assertNotNull(RegulatoryAllowChecker(homeRegion = { "US" }).check(ctx("+911601123456", on)))
        }

    @Test
    fun `the protected series start off outside India`() =
        runBlocking {
            listOf<String?>("US", "BR", null).forEach { region ->
                val checker = RegulatoryAllowChecker(homeRegion = { region })
                assertTrue(!checker.isEnabled(ctx("+911600123456")))
                assertNull(checker.check(ctx("+911600123456")))
                assertNull(checker.check(ctx("+911601123456")))
            }
        }

    @Test
    fun `an Indian SIM leaves the 140 block opt-in`() =
        runBlocking {
            val india = RegulatoryPrefixChecker(homeRegion = { "IN" })
            assertTrue(!india.isEnabled(ctx("+911401234567")))
            assertNull(india.check(ctx("+911401234567")))
        }

    /** #52: most people with a Brazilian SIM never found the 0303 switch under Telemarketing ranges. */
    @Test
    fun `Brazil's 0303 telemarketing code is blocked on a Brazilian SIM before anyone sets it`() =
        runBlocking {
            val brazil = RegulatoryPrefixChecker(homeRegion = { "BR" })
            assertTrue(brazil.isEnabled(ctx("+5530312345678")))
            assertEquals(BlockReasonCode.REGULATORY_PREFIX, brazil.check(ctx("+5530312345678"))?.reasonCode)
            assertNotNull(brazil.check(ctx("03031234567")))
            assertNull(brazil.check(ctx("+5511912345678")))

            val off = preferencesOf(SpamRepository.KEY_REG_BRAZIL_0303 to false)
            assertNull(brazil.check(ctx("+5530312345678", off)))
            listOf<String?>("US", "PT", null).forEach { region ->
                assertNull(region, RegulatoryPrefixChecker(homeRegion = { region }).check(ctx("+5530312345678")))
            }
        }

    @Test
    fun `Chile's 809 and Peru's 500 sales ranges are blocked at home, and nothing near them is`() =
        runBlocking {
            val chile = RegulatoryPrefixChecker(homeRegion = { "CL" })
            val peru = RegulatoryPrefixChecker(homeRegion = { "PE" })
            assertEquals(context.getString(R.string.reg_prefix_chile_809_match), chile.check(ctx("+56809123456"))?.description)
            assertNotNull(chile.check(ctx("809123456")))
            assertEquals(context.getString(R.string.reg_prefix_peru_500_match), peru.check(ctx("+51500123456"))?.description)
            assertNotNull(peru.check(ctx("500123456")))

            // 600 is for a service the person already has, 702 for public bodies.
            listOf("+566001234567", "+567021234567", "+56912345678", "+18095550123", "8095550123").forEach { assertNull(it, chile.check(ctx(it))) }
            // +1 809 is the Dominican Republic, wherever the phone is and even with both switches on.
            val on = preferencesOf(SpamRepository.KEY_REG_CHILE_809 to true, SpamRepository.KEY_REG_PERU_500 to true)
            listOf("CL", "PE", "US", "DO", "ES").forEach { region ->
                assertNull(region, RegulatoryPrefixChecker(homeRegion = { region }).check(ctx("+18095550123", on)))
            }

            assertNull(chile.check(ctx("+56809123456", preferencesOf(SpamRepository.KEY_REG_CHILE_809 to false))))
            assertNull(peru.check(ctx("+51500123456", preferencesOf(SpamRepository.KEY_REG_PERU_500 to false))))
            assertNull(RegulatoryPrefixChecker(homeRegion = { "US" }).check(ctx("+56809123456")))
        }

    /** #61: AGCOM delibera 156/18/CIR sets 0844 aside for sales, advertising and market research calls. */
    @Test
    fun `Italy's 0844 sales code is blocked on an Italian SIM before anyone sets it`() =
        runBlocking {
            val italy = RegulatoryPrefixChecker(homeRegion = { "IT" })
            assertTrue(italy.isEnabled(ctx("+390844123456")))
            // Italy's leading 0 stays in E.164.
            val result = italy.check(ctx("+390844123456"))
            assertEquals(BlockReasonCode.REGULATORY_PREFIX, result?.reasonCode)
            assertEquals("telemarketer", result?.type)
            assertEquals(context.getString(R.string.reg_prefix_italy_0844_match), result?.description)
            // libphonenumber has no 0844 range, so Android can leave the caller ID in national form.
            assertNotNull(italy.check(ctx("0844123456")))
            // A Rome landline, a mobile, and the 0844 digits at another length.
            assertNull(italy.check(ctx("+390612345678")))
            assertNull(italy.check(ctx("+393123456789")))
            assertNull(italy.check(ctx("08441234567")))

            val off = preferencesOf(SpamRepository.KEY_REG_ITALY_0844 to false)
            assertNull(italy.check(ctx("+390844123456", off)))
            assertNull(italy.check(ctx("0844123456", off)))
            listOf<String?>("US", "FR", "BR", null).forEach { region ->
                val elsewhere = RegulatoryPrefixChecker(homeRegion = { region })
                assertNull(region, elsewhere.check(ctx("+390844123456")))
                assertNull(region, elsewhere.check(ctx("0844123456")))
            }
            assertTrue(!RegulatoryPrefixChecker(homeRegion = { "FR" }).isEnabled(ctx("+390844123456")))
            // Turned on abroad, it matches the E.164 form; the national form is still Italy's alone.
            val on = preferencesOf(SpamRepository.KEY_REG_ITALY_0844 to true)
            assertNotNull(RegulatoryPrefixChecker(homeRegion = { "US" }).check(ctx("+390844123456", on)))
            assertNull(RegulatoryPrefixChecker(homeRegion = { "US" }).check(ctx("0844123456", on)))
        }

    /** #61: 0843 carries statistical surveys, some of them official statistics, so it waits for the person. */
    @Test
    fun `Italy's 0843 survey code stays off until someone turns it on`() =
        runBlocking {
            val italy = RegulatoryPrefixChecker(homeRegion = { "IT" })
            assertNull(italy.check(ctx("+390843123456")))
            assertNull(italy.check(ctx("0843123456")))

            val on = preferencesOf(SpamRepository.KEY_REG_ITALY_0843 to true)
            val result = italy.check(ctx("+390843123456", on))
            assertEquals(BlockReasonCode.REGULATORY_PREFIX, result?.reasonCode)
            assertEquals(context.getString(R.string.reg_prefix_italy_0843_match), result?.description)
            assertNotNull(italy.check(ctx("0843123456", on)))

            // Each code has its own switch.
            val surveysOnly =
                preferencesOf(
                    SpamRepository.KEY_REG_ITALY_0844 to false,
                    SpamRepository.KEY_REG_ITALY_0843 to true,
                )
            assertNull(italy.check(ctx("+390844123456", surveysOnly)))
            assertNotNull(italy.check(ctx("+390843123456", surveysOnly)))
        }

    @Test
    fun `Italy's codes don't catch other countries' 0844 numbers`() =
        runBlocking {
            val bothOn =
                preferencesOf(
                    SpamRepository.KEY_REG_ITALY_0844 to true,
                    SpamRepository.KEY_REG_ITALY_0843 to true,
                )
            // British and Swiss 0844 numbers drop their trunk 0 in E.164.
            assertNull(RegulatoryPrefixChecker().check(ctx("+448448001234", bothOn)))
            assertNull(RegulatoryPrefixChecker().check(ctx("+41844123456", bothOn)))
            // A British caller ID in national form, on a British phone.
            assertNull(RegulatoryPrefixChecker(homeRegion = { "GB" }).check(ctx("08448001234", bothOn)))
            assertNull(RegulatoryPrefixChecker(homeRegion = { "GB" }).check(ctx("0844800123", bothOn)))
        }

    @Test
    fun `the person's allow list and contacts still beat a code that's on by default`() {
        val prefix = RegulatoryPrefixChecker()
        assertTrue(prefix.priority < CheckerPriority.MANUAL_WHITELIST)
        assertTrue(prefix.priority < CheckerPriority.CONTACT_WHITELIST)
        assertTrue(prefix.priority < CheckerPriority.TEMPORARY_ALLOW)
    }

    @Test
    fun `the allow never fires on a blocking range and the block never fires on the allow`() =
        runBlocking {
            val everything = preferencesOf(*RegulatoryPrefix.entries.map { it.key to true }.toTypedArray())
            assertNull(RegulatoryAllowChecker().check(ctx("+34400123456", everything)))
            assertNull(RegulatoryPrefixChecker().check(ctx("+911600123456", everything)))
        }

    @Test
    fun `India non-1600 number is not allowed`() =
        runBlocking {
            assertNull(
                RegulatoryAllowChecker().check(
                    ctx("+911234567890", preferencesOf(SpamRepository.KEY_REG_INDIA_1600_ALLOW to true)),
                ),
            )
        }

    @Test
    fun `everything the person chose comes before the protected series`() {
        val theirs =
            listOf(
                CheckerPriority.CONTACTS_ONLY,
                CheckerPriority.USER_BLOCKLIST,
                CheckerPriority.SYSTEM_BLOCK_LIST,
                CheckerPriority.WILDCARD_RULE,
                CheckerPriority.HASH_WILDCARD_RULE,
                CheckerPriority.REGULATORY_PREFIX,
                CheckerPriority.TIME_BLOCK,
                CheckerPriority.MEETING_MODE,
            )
        assertTrue(theirs.all { it > CheckerPriority.REGULATORY_ALLOW })
    }

    @Test
    fun `on an Indian phone 140 rings past automatic layers whatever its switch says`() =
        runBlocking {
            val allow = RegulatoryAllowChecker(homeRegion = { "IN" })
            for (switch in listOf(true, false)) {
                val prefs = preferencesOf(SpamRepository.KEY_REG_INDIA_140 to switch)
                for (number in listOf("+911401234567", "1401234567", "01401234567")) {
                    assertTrue(allow.isEnabled(ctx(number, prefs)))
                    val result = allow.check(ctx(number, prefs))
                    assertEquals("$number, switch $switch", false, result?.shouldBlock)
                    assertEquals(context.getString(R.string.reg_prefix_india_140_match), result?.description)
                    assertTrue(ctx(number, prefs).copy(homeRegionIso = "IN").ringsPastAutomatic)
                }
            }
        }

    @Test
    fun `140 gets no such pass elsewhere or for a text`() =
        runBlocking {
            assertNull(RegulatoryAllowChecker(homeRegion = { "US" }).check(ctx("+911401234567")))
            assertNull(RegulatoryAllowChecker(homeRegion = { null }).check(ctx("+911401234567")))
            assertNull(RegulatoryAllowChecker(homeRegion = { "IN" }).check(ctx("+911401234567").copy(smsBody = "Sale today")))
            assertTrue(!ctx("+911401234567").copy(homeRegionIso = "US").ringsPastAutomatic)
            assertTrue(!ctx("+911401234567").copy(homeRegionIso = "IN", smsBody = "Sale today").ringsPastAutomatic)
        }

    @Test
    fun `turning a protected series off gives it back to the automatic layers`() =
        runBlocking {
            val off = preferencesOf(SpamRepository.KEY_REG_INDIA_1600_ALLOW to false)
            assertTrue(!ctx("+911600123456", off).copy(homeRegionIso = "IN").ringsPastAutomatic)
            assertTrue(ctx("+911601123456", off).copy(homeRegionIso = "IN").ringsPastAutomatic)
        }

    @Test
    fun `regulatory prefix sits below the downloaded prefix matcher`() {
        val prefix = RegulatoryPrefixChecker()
        assertTrue(prefix.priority < CheckerPriority.PREFIX_MATCH)
        assertTrue(prefix.priority > CheckerPriority.STIR_SHAKEN_TRUSTED)
    }
}
