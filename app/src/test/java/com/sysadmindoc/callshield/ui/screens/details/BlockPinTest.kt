package com.sysadmindoc.callshield.ui.screens.details

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import android.telephony.TelephonyManager
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CommunityContributor
import com.sysadmindoc.callshield.data.CommunityContributor.ContributeOutcome
import com.sysadmindoc.callshield.data.CommunityContributor.ContributeResult
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.service.SpamActionReceiver
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.PIN_ENTRY_FIELD_TAG
import com.sysadmindoc.callshield.ui.PIN_ENTRY_SUBMIT_TAG
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * Blocking a trusted caller deletes their entry, and with it the family's
 * question, the photo or the ring sound. Removing the entry asked for the
 * Settings PIN, while a tap on Block did the same with nothing asked (#53, #60).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class BlockPinTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val sent = mutableListOf<String>()
    private val originalTransport = CommunityContributor.transport
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var viewModel: MainViewModel
    private val repo get() = fixture.repository
    private val dao get() = fixture.dao

    @Before
    fun setUp() {
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso("us")
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        fixture = IsolatedRepositoryFixture(context)
        SpamRepository.replaceInstanceForTests(fixture.repository)
        CommunityContributor.transport = { report ->
            synchronized(sent) { sent += report.number }
            ContributeResult(true, "faked in test", ContributeOutcome.REPORTED_SPAM)
        }
        val adapter = SpamRepositoryAdapter(fixture.repository)
        viewModel =
            MainViewModel(
                appContext = context,
                repo = fixture.repository,
                syncDatabase = SyncDatabaseUseCase(adapter),
                manageBlocklist = ManageBlocklistUseCase(adapter),
                exportLogs = ExportLogsUseCase(context),
            )
        shadowOf(Looper.getMainLooper()).idle()
        ShadowToast.reset()
    }

    @After
    fun tearDown() {
        ViewModelStore().apply { put("viewModel", viewModel) }.clear()
        shadowOf(Looper.getMainLooper()).idle()
        CommunityContributor.transport = originalTransport
        SpamRepository.replaceInstanceForTests(null)
        fixture.close()
    }

    @Test
    fun `only a block that would delete a question, photo or ring needs the PIN`() {
        await {
            repo.addToWhitelist(ROSA, "caregiver", reminder = "What's the dog's name?")
            repo.addToWhitelist(PLAIN, "pharmacy")
        }
        assertFalse("no PIN is set", await { repo.blockNeedsPin(listOf(ROSA)) })

        await { repo.setSettingsPin("2468") }

        assertTrue(await { repo.blockNeedsPin(listOf(ROSA)) })
        assertTrue("another spelling", await { repo.blockNeedsPin(listOf("(212) 555-0141")) })
        assertTrue("one of several", await { repo.blockNeedsPin(listOf(PLAIN, ROSA)) })
        assertFalse("nothing of theirs to lose", await { repo.blockNeedsPin(listOf(PLAIN)) })
        assertFalse("a stranger", await { repo.blockNeedsPin(listOf("+12125550999")) })
    }

    @Test
    fun `a photo or a ring counts, an entry that ran out or only covers the number doesn't`() {
        await {
            repo.setSettingsPin("2468")
            repo.addToWhitelist(ROSA, "caregiver")
            val rosa = requireNotNull(dao.findWhitelistEntry(ROSA))
            dao.insertWhitelistEntry(rosa.copy(photoFile = "rosa.jpg"))
        }
        assertTrue("photo", await { repo.blockNeedsPin(listOf(ROSA)) })

        await { dao.insertWhitelistEntry(requireNotNull(dao.findWhitelistEntry(ROSA)).copy(photoFile = "", ringFile = "rosa.ogg", rangeDigits = 2)) }
        assertTrue("ring", await { repo.blockNeedsPin(listOf(ROSA)) })
        assertFalse("a block of a number in the range leaves the entry", await { repo.blockNeedsPin(listOf("+12125550142")) })

        await { dao.insertWhitelistEntry(requireNotNull(dao.findWhitelistEntry(ROSA)).copy(rangeDigits = 0, expiresAt = System.currentTimeMillis() - 1_000L)) }
        assertFalse("ran out", await { repo.blockNeedsPin(listOf(ROSA)) })
    }

    @Test
    fun `Block on a trusted caller with a question asks for the PIN and blocks once it's right`() {
        await {
            repo.addToWhitelist(ROSA, "caregiver", reminder = "What's the dog's name?")
            repo.setSettingsPin("2468")
        }
        tapBlock(ROSA)

        waitUntil { count(PIN_ENTRY_FIELD_TAG) > 0 || isBlocked(ROSA) }
        assertFalse("nothing is blocked before the PIN", isBlocked(ROSA))
        assertNotNull(await { dao.findWhitelistEntry(ROSA) })

        composeRule.onNodeWithTag(PIN_ENTRY_FIELD_TAG).performTextInput("2468")
        composeRule.onNodeWithTag(PIN_ENTRY_SUBMIT_TAG).performClick()

        waitUntil { isBlocked(ROSA) }
        assertNull(await { dao.findWhitelistEntry(ROSA) })
    }

    @Test
    fun `Block on any other number goes ahead with a PIN set`() {
        await { repo.setSettingsPin("2468") }
        tapBlock(PLAIN)

        waitUntil { isBlocked(PLAIN) || count(PIN_ENTRY_FIELD_TAG) > 0 }

        assertTrue(isBlocked(PLAIN))
        assertEquals(0, count(PIN_ENTRY_FIELD_TAG))
    }

    /** The after-call screen and its notification have nowhere to type a PIN. */
    @Test
    fun `Spam after a call neither blocks nor reports a caller the PIN guards, and says where to go`() {
        await {
            repo.addToWhitelist(ROSA, "caregiver", reminder = "What's the dog's name?")
            repo.setSettingsPin("2468")
        }

        val work = SpamActionReceiver.spamFeedback(context, ROSA)
        await { work() }

        assertFalse(isBlocked(ROSA))
        assertNotNull(await { dao.findWhitelistEntry(ROSA) })
        assertEquals(emptyList<String>(), synchronized(sent) { sent.toList() })
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(context.getString(R.string.block_needs_settings_pin), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `Block on a notification leaves a caller the PIN guards alone`() {
        await {
            repo.addToWhitelist(ROSA, "caregiver", reminder = "What's the dog's name?")
            repo.setSettingsPin("2468")
        }
        assertNotNull(context.getSystemService(NotificationManager::class.java))

        assertTrue(await { SpamActionReceiver.refusedForPin(context, ROSA) })
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(context.getString(R.string.block_needs_settings_pin), ShadowToast.getTextOfLatestToast())

        ShadowToast.reset()
        assertFalse(await { SpamActionReceiver.refusedForPin(context, PLAIN) })
        assertEquals(0, ShadowToast.shownToastCount())
    }

    private fun tapBlock(number: String) {
        composeRule.setContent { CallShieldTheme { NumberDetailScreen(number, viewModel, onBack = {}) } }
        // The live check's card loads late and pushes the buttons down.
        waitUntil { composeRule.onAllNodes(hasText(context.getString(R.string.detail_block)) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
            Thread.sleep(25)
        }
        composeRule.onNode(hasText(context.getString(R.string.detail_block)) and hasClickAction()).performScrollTo().performClick()
    }

    private fun isBlocked(number: String): Boolean = await { dao.findByNumber(number)?.isUserBlocked == true }

    private fun count(tag: String): Int = composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out" }
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
            Thread.sleep(20)
        }
    }

    /** Off the main thread, with the main looper kept moving (ProtectionHoldTest.await). */
    private fun <T> await(block: suspend () -> T): T {
        val result = CoroutineScope(Dispatchers.IO).async { block() }
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!result.isCompleted) {
            if (System.currentTimeMillis() >= deadline) {
                result.cancel()
                error("The settings store didn't answer")
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return runBlocking { result.await() }
    }

    private companion object {
        const val ROSA = "+12125550141"
        const val PLAIN = "+12125550177"
        const val TIMEOUT_MS = 20_000L
    }
}
