package com.sysadmindoc.callshield.data

import android.content.Context
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.checker.CheckerDependencies
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.Calendar

/**
 * The shipped model learned the area code, not the number: its clean training
 * numbers came from 20 area codes, so every toll-free number and every number
 * from a big-city code scored about 0.99 (discussion #9, a toll-free
 * order-status text blocked at 99%). An area code alone must never decide.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SpamMLAreaCodeGuardTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var scorer: SpamMLScorer

    @Before
    fun setUp() {
        scorer = SpamMLScorer()
        val parseModel = SpamMLScorer::class.java.getDeclaredMethod("parseModel", String::class.java).also { it.isAccessible = true }
        val stateField = SpamMLScorer::class.java.getDeclaredField("state").also { it.isAccessible = true }
        val parsed = parseModel.invoke(scorer, locate("data/spam_model_weights.json").readText())
        assertNotNull("The shipped model must parse", parsed)
        stateField.set(scorer, parsed)
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso("us")
        PhoneIdentityCanonicalizer.resetCacheForTests()
    }

    @After
    fun tearDown() {
        PhoneIdentityCanonicalizer.resetCacheForTests()
    }

    @Test
    fun `an ordinary toll-free number is not spam to the model`() {
        listOf("+18337214963", "+18002753318", "+18884617205", "+18774306291", "+18665123847", "+18553908172", "+18447261935").forEach {
            val verdict = scorer.verdict(it)
            assertFalse("$it scored ${verdict.confidence}%", verdict.isSpam)
        }
    }

    @Test
    fun `an ordinary number from a big-city area code is not spam to the model`() {
        listOf("+14157340123", "+16467218830", "+19172064518", "+12133847291", "+14048216637", "+17138402916").forEach {
            val verdict = scorer.verdict(it)
            assertFalse("$it scored ${verdict.confidence}%", verdict.isSpam)
        }
    }

    @Test
    fun `a number whose digits carry the verdict is still flagged`() {
        // An exchange that can't exist plus a 0000 subscriber block.
        assertTrue(scorer.verdict("+12021110000").isSpam)
        assertTrue(scorer.isSpamAtHour(SpamMLScorer.ML_SPAM_CANARY, SpamMLScorer.ML_SPAM_CANARY_HOUR))
        assertFalse(scorer.isSpamAtHour(SpamMLScorer.ML_CLEAN_CANARY, SpamMLScorer.ML_CLEAN_CANARY_HOUR))
    }

    @Test
    fun `the guard only ever lowers the model's score`() {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        listOf("+18337214963", "+14157340123", "+12125550199", "+17175553412", "+12021110000", "+18002000000").forEach {
            val raw = scorer.scoreFeaturesForContract(scorer.extractFeaturesForContract(it, hour), useLogisticFallback = false)
            assertTrue("$it", scorer.score(it) <= raw)
        }
    }

    @Test
    fun `the shipped fallback has nothing but the area code, so it flags nothing`() {
        listOf("+18337214963", "+14157340123", SpamMLScorer.ML_SPAM_CANARY).forEach {
            assertFalse(it, scorer.isSpamAtHour(it, 0, useLogisticFallback = true))
        }
    }

    @Test
    fun `a toll-free order-status text and a toll-free call get past the model`() {
        val fixture =
            IsolatedRepositoryFixture(
                context,
                checkerDependencies = CheckerDependencies(spamMLScorer = scorer, campaignDetector = CampaignDetector()),
            )
        fixture.use {
            val text =
                runBlocking {
                    it.repository.isSpamSms(
                        "+18337214963",
                        "Your order 48213 has shipped and should arrive Thursday. Reply STOP to opt out.",
                    )
                }
            assertNotEquals("ml_scorer", text.matchSource)
            assertFalse(text.isSpam)

            val call = runBlocking { it.repository.isSpam("+18337214963") }
            assertNotEquals("ml_scorer", call.matchSource)
        }
    }

    private fun locate(relativePath: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("Could not find $relativePath walking up from ${File("").absolutePath}")
    }
}
