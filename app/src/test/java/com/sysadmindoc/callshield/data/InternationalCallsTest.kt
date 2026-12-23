package com.sysadmindoc.callshield.data

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.checker.CheckerDependencies
import com.sysadmindoc.callshield.data.checker.CheckerPriority
import com.sysadmindoc.callshield.data.checker.PipelineTraceVerdict
import com.sysadmindoc.callshield.domain.model.SpamCheckResult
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSubscriptionManager.SubscriptionInfoBuilder
import java.util.Locale

/** "Block international calls": what counts as abroad, and what still rings, through the real checker chain. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class InternationalCallsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val telephony = shadowOf(context.getSystemService(TelephonyManager::class.java))
    private lateinit var fixture: IsolatedRepositoryFixture

    private val london = "+442079460123"
    private val kingston = "+18765551234"

    @Before
    fun setUp() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.READ_CONTACTS)
        setSim("us")
    }

    @After
    fun tearDown() {
        if (::fixture.isInitialized) fixture.close()
        setSim("")
    }

    private fun setSim(country: String) {
        telephony.setSimCountryIso(country)
        telephony.setNetworkCountryIso("")
        PhoneIdentityCanonicalizer.resetCacheForTests()
    }

    private fun start(vararg allowed: String) {
        fixture =
            IsolatedRepositoryFixture(
                context,
                checkerDependencies = CheckerDependencies(spamHeuristics = SpamHeuristics(), spamMLScorer = SpamMLScorer(), campaignDetector = CampaignDetector()),
            )
        runBlocking {
            fixture.repository.setHeuristics(false)
            fixture.repository.setMlScorer(false)
            fixture.repository.setBlockInternational(true)
            fixture.repository.setInternationalAllowed(allowed.toSet())
        }
    }

    private fun screen(number: String): SpamCheckResult = runBlocking { fixture.repository.isSpam(number) }

    private fun country(
        number: String,
        home: String?,
    ): String? = InternationalCalls.abroad(number, home)?.countryIso

    @Test
    fun `a US phone hears from home and blocks the rest`() {
        start()
        assertEquals("international", screen(london).matchSource)
        assertEquals("International call from United Kingdom", screen(london).description)
        assertEquals("International call from Jamaica", screen(kingston).description)
        assertFalse("Canada is home", screen("+14165551234").isSpam)
        assertFalse("toll-free is home", screen("+18005551234").isSpam)
        assertFalse("national form is home", screen("2125550123").isSpam)
        assertTrue("dialed with 011", screen("011442079460123").isSpam)
    }

    @Test
    fun `the country's name is in the phone's language`() {
        RuntimeEnvironment.setQualifiers("+es")
        start()
        assertEquals("Llamada internacional desde Reino Unido", screen(london).description)
    }

    @Test
    fun `a German phone reads its own numbers as home in every spelling`() {
        setSim("de")
        start()
        for (number in listOf("01701234567", "+491701234567", "00491701234567")) {
            assertFalse(number, screen(number).isSpam)
        }
        assertEquals("International call from Austria", screen("+436641234567").description)
        assertEquals("International call from Austria", screen("00436641234567").description)
    }

    @Test
    fun `a picked country still rings`() {
        start("+44", "+1876")
        assertFalse(screen(london).isSpam)
        assertFalse(screen(kingston).isSpam)
        assertTrue("another Caribbean country", screen("+18095551234").isSpam)
        assertTrue("another country", screen("+33142685300").isSpam)
    }

    @Test
    fun `a contact still rings, also with contacts not trusted for the rest`() {
        Robolectric.setupContentProvider(EveryoneIsAContact::class.java, ContactsContract.AUTHORITY)
        start()
        assertFalse(screen(london).isSpam)
        runBlocking { fixture.repository.setContactWhitelist(false) }
        assertFalse(screen(london).isSpam)
    }

    @Test
    fun `without contacts access it blocks nothing, since it can't tell who to let through`() {
        shadowOf(context as Application).denyPermissions(Manifest.permission.READ_CONTACTS)
        start()
        assertFalse(screen(london).isSpam)
    }

    @Test
    fun `calls from either SIM's country are from home`() {
        val sims =
            listOf("us", "gb").mapIndexed { slot, country ->
                SubscriptionInfoBuilder
                    .newBuilder()
                    .setId(slot + 1)
                    .setSimSlotIndex(slot)
                    .setCountryIso(country)
                    .buildSubscriptionInfo()
            }
        shadowOf(context.getSystemService(SubscriptionManager::class.java)).setActiveSubscriptionInfos(*sims.toTypedArray())
        PhoneIdentityCanonicalizer.resetCacheForTests()
        start()

        assertFalse(screen(london).isSpam)
        assertFalse(screen("+12125550123").isSpam)
        assertEquals("International call from Jamaica", screen(kingston).description)
    }

    @Test
    fun `someone just called still gets through`() {
        Robolectric.setupContentProvider(DialedLondon::class.java, CallLog.AUTHORITY)
        start()
        assertEquals("recently_dialed", screen(london).matchSource)
        assertTrue(screen("+33142685300").isSpam)
    }

    @Test
    fun `an allowed number still rings`() {
        start()
        runBlocking { fixture.repository.addToWhitelist(london) }
        assertEquals("manual_whitelist", screen(london).matchSource)
    }

    @Test
    fun `without a SIM or a network it blocks nothing, whatever the language says`() {
        setSim("")
        start()
        assertEquals("US", PhoneIdentityCanonicalizer.cachedFromContext(context).homeRegionIso)
        assertNull(PhoneIdentityCanonicalizer.cachedCarrierRegion(context))
        assertFalse(screen(london).isSpam)

        // The network alone is enough.
        telephony.setNetworkCountryIso("us")
        PhoneIdentityCanonicalizer.resetCacheForTests()
        assertTrue(screen("+33142685300").isSpam)
    }

    @Test
    fun `with the region rules on too, the reason names the rule that blocked`() {
        start()
        runBlocking {
            fixture.repository.setAllowedRegions(setOf("NY", "+44"))
            fixture.repository.setRegionBlock(true)
        }
        assertEquals("only this switch blocks London", "international", screen(london).matchSource)
        assertEquals("only the region rules block Los Angeles", "region_block", screen("+12135550123").matchSource)
        assertFalse("both let New York through", screen("+12125550123").isSpam)

        runBlocking { fixture.repository.setInternationalAllowed(setOf("+33")) }
        assertEquals("only the region rules block Paris", "region_block", screen("+33142685300").matchSource)
    }

    @Test
    fun `a text from abroad isn't touched`() {
        start()
        val result = runBlocking { fixture.repository.isSpamSms(london, "See you at dinner tonight, love you") }
        assertFalse(result.matchSource, result.matchSource == "international")
    }

    @Test
    fun `off, it blocks nothing`() {
        start()
        runBlocking { fixture.settingsStore.edit { it.remove(SpamRepository.KEY_BLOCK_INTERNATIONAL) } }
        assertFalse(screen(london).isSpam)
    }

    @Test
    fun `every allow the region rules respect comes before it`() {
        start()
        val order = runBlocking { fixture.repository.traceRules(london) }.entries.map { it.checkerName }
        val rule = order.indexOf("international")
        assertEquals(PipelineTraceVerdict.BLOCK, runBlocking { fixture.repository.traceRules(london) }.entries[rule].verdict)
        for (allow in listOf("manual_whitelist", "contact_whitelist", "temporary_allow", "recently_dialed", "emergency_callback", "answered_caller", "repeated_urgent")) {
            assertTrue(allow, order.indexOf(allow) in 0 until rule)
        }
        assertEquals("right before the region rules", "region_block", order[rule + 1])
        assertTrue(CheckerPriority.INTERNATIONAL_BLOCK < CheckerPriority.CALLER_NAME_TRUST)
    }

    @Test
    fun `North America is read by area code`() {
        assertNull(country("+17875551234", "US"))
        assertNull("Puerto Rico calls the mainland", InternationalCalls.abroad("+12125550123", "PR"))
        assertNull("Canada calls the US", InternationalCalls.abroad("+12125550123", "CA"))
        assertEquals("DO", country("+18095551234", "CA"))
        assertEquals("the US is abroad for Jamaica", "US", country("+12125550123", "JM"))
        assertNull("658 is Jamaica too", InternationalCalls.abroad("+16585551234", "JM"))
        // From elsewhere every +1 number is abroad, named when it can be.
        assertEquals("US", country("+12125550123", "DE"))
        assertNotNull(InternationalCalls.abroad("+18005551234", "DE"))
        assertNull(country("+18005551234", "DE"))
    }

    @Test
    fun `shared calling codes are one home, and unreadable numbers are never abroad`() {
        assertNull(InternationalCalls.abroad("+441534123456", "GB"))
        assertNull(InternationalCalls.abroad("+77012345678", "RU"))
        assertEquals("KZ", country("+77012345678", "DE"))
        assertNull("no number", InternationalCalls.abroad("", "US"))
        assertNull("a prefix that leads nowhere", InternationalCalls.abroad("000000", "DE"))
        assertNull(InternationalCalls.abroad("+0170123456", "DE"))
        assertNull("no home", InternationalCalls.abroad(london, null))
        // A satellite phone belongs to no country, but it isn't home.
        assertEquals(InternationalCalls.Abroad("88163123456", null), InternationalCalls.abroad("+88163123456", "US"))
    }

    @Test
    fun `allowed countries are calling codes`() {
        val typed = InternationalCalls.parse("+52, 44, +1 (876), NY, +999")
        assertEquals(setOf("+52", "+44", "+1876"), typed.allowed)
        assertEquals(listOf("NY", "+999"), typed.unknown)
        assertEquals(listOf("Kazakhstan"), InternationalCalls.countryNames(setOf("+77"), Locale.US))
        assertEquals(listOf("Russia", "Kazakhstan"), InternationalCalls.countryNames(setOf("+7"), Locale.US))
        assertEquals(listOf("Mexico", "United Kingdom", "Jamaica"), InternationalCalls.countryNames(typed.allowed, Locale.US))
        assertEquals(listOf("United States", "Canada"), InternationalCalls.countryNames(setOf("+1"), Locale.US))

        val american = InternationalCalls.abroad("+12125550123", "DE")!!
        val jamaican = InternationalCalls.abroad(kingston, "DE")!!
        val tollFree = InternationalCalls.abroad("+18005551234", "DE")!!
        assertTrue(InternationalCalls.isAllowed(american, setOf("+1")))
        assertTrue(InternationalCalls.isAllowed(tollFree, setOf("+1")))
        assertFalse(InternationalCalls.isAllowed(jamaican, setOf("+1")))
        assertFalse("region codes aren't countries", InternationalCalls.isAllowed(american, setOf("NY")))
    }

    /** The outgoing call to London, for any call log query. */
    class DialedLondon : EmptyProvider() {
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val columns = projection ?: emptyArray()
            val outgoing = selectionArgs?.contains(CallLog.Calls.OUTGOING_TYPE.toString()) == true
            return MatrixCursor(columns).apply {
                if (outgoing) addRow(columns.map { if (it == CallLog.Calls.NUMBER) "+442079460123" else null })
            }
        }
    }

    class EveryoneIsAContact : EmptyProvider() {
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor =
            MatrixCursor(arrayOf(ContactsContract.PhoneLookup._ID)).apply {
                if (uri.pathSegments.firstOrNull() == "phone_lookup") addRow(arrayOf<Any>(1L))
            }
    }

    abstract class EmptyProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }
}
