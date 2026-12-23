package com.sysadmindoc.callshield.data

import android.Manifest
import android.app.Application
import android.content.Context
import android.telecom.Connection
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.checker.BlockResult
import com.sysadmindoc.callshield.data.checker.CheckContext
import com.sysadmindoc.callshield.data.checker.CheckerDependencies
import com.sysadmindoc.callshield.data.checker.CheckerPipeline
import com.sysadmindoc.callshield.data.checker.CheckerPriority
import com.sysadmindoc.callshield.data.checker.IChecker
import com.sysadmindoc.callshield.data.checker.PipelineTraceVerdict
import com.sysadmindoc.callshield.data.checker.RegulatoryAllowChecker
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.domain.model.CallerIdentity
import com.sysadmindoc.callshield.domain.model.SpamCheckResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSubscriptionManager.SubscriptionInfoBuilder

/**
 * TRAI doesn't let a call app block or flag India's 140, 1600 and 1601 calls
 * by itself, so on an Indian phone they ring past every automatic layer. The
 * person's own blocks and modes still stop them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class IndiaTraiSeriesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val series = listOf("+911401234567", "+911600123456", "+911601123456")
    private lateinit var fixture: IsolatedRepositoryFixture

    @Before
    fun setUp() = startOn("in")

    @After
    fun tearDown() {
        fixture.close()
        setSim("")
    }

    private fun setSim(country: String) {
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso(country)
        PhoneIdentityCanonicalizer.resetCacheForTests()
    }

    private fun setSims(vararg countries: String) {
        val sims =
            countries.mapIndexed { slot, country ->
                SubscriptionInfoBuilder
                    .newBuilder()
                    .setId(slot + 1)
                    .setSimSlotIndex(slot)
                    .setCountryIso(country)
                    .buildSubscriptionInfo()
            }
        shadowOf(context.getSystemService(SubscriptionManager::class.java)).setActiveSubscriptionInfos(*sims.toTypedArray())
        PhoneIdentityCanonicalizer.resetCacheForTests()
    }

    private fun startOn(country: String) {
        setSim(country)
        fixture =
            IsolatedRepositoryFixture(
                context,
                checkerDependencies = CheckerDependencies(spamHeuristics = SpamHeuristics(), spamMLScorer = SpamMLScorer(), campaignDetector = CampaignDetector()),
            )
    }

    private fun screen(number: String): SpamCheckResult = runBlocking { fixture.repository.isSpam(number) }

    @Suppress("DEPRECATION")
    private fun screenUnverified(number: String): SpamCheckResult = runBlocking { fixture.repository.isSpam(number, callerIdentity = CallerIdentity(verificationStatus = Connection.VERIFICATION_STATUS_FAILED)) }

    private fun listAsSpam(number: String) = runBlocking { fixture.dao.insertNumber(SpamNumber(number = number, type = "robocall", reports = 90, source = "github")) }

    /** Three blocked calls in the hour is rapid fire, which clears the bar in aggressive mode. */
    private fun makeRapidFire(number: String) =
        runBlocking {
            fixture.settingsStore.edit { it[SpamRepository.KEY_AGGRESSIVE_MODE] = true }
            repeat(3) { fixture.repository.logBlockedCall(number, matchReason = "user_blocklist", timestamp = System.currentTimeMillis() - it * 1_000L) }
        }

    @Test
    fun `the series ring past a database hit on an Indian SIM`() {
        for (number in series) {
            listAsSpam(number)
            val result = screen(number)
            assertFalse(number, result.isSpam)
            assertEquals(number, "regulatory_allow", result.matchSource)
        }
    }

    @Test
    fun `the series ring past a heuristic hit on an Indian SIM`() {
        for (number in series) {
            makeRapidFire(number)
            assertFalse(number, screen(number).isSpam)
        }
        // The same history blocks an ordinary Indian number, so the hit is real.
        makeRapidFire("+919812345678")
        assertEquals("heuristic", screen("+919812345678").matchSource)
    }

    @Test
    fun `the series ring past a model score`() {
        // The model reads North American numbers only, so it stands in here.
        val model =
            object : IChecker {
                override val priority = CheckerPriority.ML_SCORER
                override val name = "ml_scorer"
                override val isAutomatic = true

                override suspend fun check(ctx: CheckContext) = BlockResult.block("ml_scorer", "robocall", confidence = 99)
            }
        val chain = listOf(model, RegulatoryAllowChecker(homeRegion = { "IN" }))
        for (number in series) {
            val ctx = CheckContext(appContext = context, number = number, realtimeCall = true, prefs = emptyPreferences(), homeRegionIso = "IN")
            val (result, trace) = runBlocking { CheckerPipeline.runWithDiagnostics(chain, ctx).result to CheckerPipeline.traceAll(chain, ctx) }
            assertEquals(number, "regulatory_allow", result?.matchSource)
            assertEquals(PipelineTraceVerdict.PASS, trace.entries.first { it.checkerName == "ml_scorer" }.verdict)
        }
        val ordinary = CheckContext(appContext = context, number = "+919812345678", realtimeCall = true, prefs = emptyPreferences(), homeRegionIso = "IN")
        assertEquals("ml_scorer", runBlocking { CheckerPipeline.runWithDiagnostics(chain, ordinary).result }?.matchSource)
    }

    @Test
    fun `a failed caller ID check doesn't stop the series either`() {
        for (number in series) assertEquals(number, "regulatory_allow", screenUnverified(number).matchSource)
        assertEquals("stir_shaken_failed", screenUnverified("+919812345678").matchSource)
    }

    @Test
    fun `an Indian SIM in the second slot counts as well`() {
        fixture.close()
        setSim("us")
        setSims("us", "in")
        fixture = IsolatedRepositoryFixture(context)

        assertTrue(OperatorReporting.appliesTo(context))
        for (number in series) {
            listAsSpam(number)
            assertFalse(number, screen(number).isSpam)
        }
        val on = runBlocking { fixture.repository.enabledRegulatoryPrefixes.first() }
        assertTrue(on.toString(), RegulatoryPrefix.INDIA_1601 in on)
        // The other SIM's numbers are screened as before.
        listAsSpam("+12125550123")
        assertEquals("database", screen("+12125550123").matchSource)
    }

    @Test
    fun `the person's own block still stops each series`() {
        for (number in series) {
            runBlocking { fixture.repository.blockNumber(number) }
            assertEquals(number, "user_blocklist", screen(number).matchSource)
        }
    }

    @Test
    fun `a wildcard rule still stops each series`() {
        runBlocking { fixture.repository.addWildcardRule("+9114*") }
        runBlocking { fixture.repository.addWildcardRule("+9116*") }
        for (number in series) assertTrue(number, screen(number).isSpam)
    }

    @Test
    fun `the 140 switch still blocks 140 and nothing else`() {
        runBlocking { fixture.settingsStore.edit { it[SpamRepository.KEY_REG_INDIA_140] = true } }
        assertEquals("regulatory_prefix", screen("+911401234567").matchSource)
        assertFalse(screen("+911600123456").isSpam)
    }

    @Test
    fun `quiet hours and contacts-only mode still stop each series`() {
        runBlocking {
            fixture.settingsStore.edit {
                it[SpamRepository.KEY_TIME_BLOCK] = true
                // The same start and end hour is all day.
                it[SpamRepository.KEY_TIME_BLOCK_START] = 8
                it[SpamRepository.KEY_TIME_BLOCK_END] = 8
            }
        }
        for (number in series) assertEquals(number, "time_block", screen(number).matchSource)

        // Contacts-only mode is paused while CallShield can't read the contacts.
        shadowOf(context as Application).grantPermissions(Manifest.permission.READ_CONTACTS)
        runBlocking { fixture.repository.setContactsOnly(true) }
        for (number in series) assertEquals(number, "contacts_only", screen(number).matchSource)
    }

    @Test
    fun `on another country's SIM a listed 140 or 1600 number is blocked as before`() {
        fixture.close()
        startOn("us")
        for (number in series) {
            listAsSpam(number)
            assertEquals(number, "database", screen(number).matchSource)
        }
    }

    @Test
    fun `a region rule doesn't stop an Indian series on an Indian SIM`() {
        runBlocking {
            fixture.settingsStore.edit {
                it[SpamRepository.KEY_REGION_BLOCK] = true
                it[SpamRepository.KEY_ALLOWED_REGIONS] = setOf("US")
            }
        }
        for (number in series) assertFalse(number, screen(number).isSpam)
    }
}
