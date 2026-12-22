package com.sysadmindoc.callshield.ui

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Looper
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CommunityContributor
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.OperatorReporting
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.data.SpamRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * What the after-call screen shows once Mark spam & block is tapped on an
 * Indian SIM: the number is blocked, and the sheet says where to report it,
 * with a button into TRAI's DND app only when that app is installed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class OperatorReportSheetTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val number = "+919812345678"
    private val originalTransport = CommunityContributor.transport
    private lateinit var fixture: IsolatedRepositoryFixture
    private var sent = 0

    @Before
    fun setUp() {
        setSim("in")
        fixture = IsolatedRepositoryFixture(context)
        SpamRepository.replaceInstanceForTests(fixture.repository)
        runBlocking { fixture.repository.setPostCallScreen(true) }
        CommunityContributor.transport = {
            sent++
            error("nothing may be sent")
        }
    }

    @After
    fun tearDown() {
        shadowOf(Looper.getMainLooper()).idle()
        CommunityContributor.transport = originalTransport
        SpamRepository.replaceInstanceForTests(null)
        SpamRepository.cachePostCallScreenEnabled(context, false)
        fixture.close()
        setSim("")
    }

    private fun setSim(country: String) {
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso(country)
        PhoneIdentityCanonicalizer.resetCacheForTests()
    }

    private fun installDndApp() {
        val main = ComponentName(OperatorReporting.TRAI_DND_PACKAGE, "${OperatorReporting.TRAI_DND_PACKAGE}.Main")
        shadowOf(context.packageManager).apply {
            addActivityIfNotPresent(main)
            addIntentFilterForActivity(main, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        }
    }

    private fun shows(text: String) = composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun markSpam(): ActivityScenario<PostCallActivity> {
        val scenario =
            ActivityScenario.launch<PostCallActivity>(
                Intent(TelecomManager.ACTION_POST_CALL)
                    .setClass(context, PostCallActivity::class.java)
                    .putExtra(TelecomManager.EXTRA_HANDLE, Uri.parse("tel:$number")),
            )
        composeRule.waitUntil(5_000) { shows(context.getString(R.string.post_call_mark_spam)) }
        composeRule.onNodeWithText(context.getString(R.string.post_call_mark_spam)).performClick()
        composeRule.waitUntil(5_000) { shows(context.getString(R.string.operator_report_body)) }
        return scenario
    }

    @Test
    fun `without the DND app the sheet blocks here and only says how to report`() {
        markSpam().use {
            assertTrue(shows(context.getString(R.string.operator_report_blocked)))
            assertTrue(!shows(context.getString(R.string.operator_report_open_app)))
            assertEquals(true, runBlocking { fixture.dao.findByNumber(number) }?.isUserBlocked)
            assertEquals(0, sent)
        }
    }

    @Test
    fun `with the DND app installed its button opens it`() {
        installDndApp()
        markSpam().use {
            composeRule.onNodeWithText(context.getString(R.string.operator_report_open_app)).performScrollTo().performClick()
            composeRule.waitForIdle()

            assertEquals(OperatorReporting.TRAI_DND_PACKAGE, shadowOf(context as Application).nextStartedActivity?.component?.packageName)
            assertEquals(0, sent)
        }
    }

    @Test
    fun `Undo on the sheet takes the block back`() {
        markSpam().use {
            composeRule.onNodeWithText(context.getString(R.string.detail_undo)).performClick()
            composeRule.waitUntil(5_000) { runBlocking { fixture.dao.findByNumber(number) }?.isUserBlocked != true }
            assertTrue(shows(context.getString(R.string.overlay_block_undone)))
        }
    }
}
