package com.sysadmindoc.callshield.ui.screens.details

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.provider.CallLog
import android.telephony.TelephonyManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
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
import com.sysadmindoc.callshield.CallShieldApp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CommunityContributor
import com.sysadmindoc.callshield.data.CommunityContributor.ContributeOutcome
import com.sysadmindoc.callshield.data.CommunityContributor.ContributeResult
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.model.BlockedCall
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.service.NotificationHelper
import com.sysadmindoc.callshield.service.SpamActionReceiver
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.PIN_ENTRY_FIELD_TAG
import com.sysadmindoc.callshield.ui.PIN_ENTRY_SUBMIT_TAG
import com.sysadmindoc.callshield.ui.rememberBlockGuard
import com.sysadmindoc.callshield.ui.reviveAndroidUiDispatcher
import com.sysadmindoc.callshield.ui.screens.main.BlockedLogScreen
import com.sysadmindoc.callshield.ui.screens.main.BlocklistScreen
import com.sysadmindoc.callshield.ui.screens.recent.RecentCall
import com.sysadmindoc.callshield.ui.screens.recent.RecentCallsScreen
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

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

        tapBlockOnNotification(ROSA)
        assertFalse(isBlocked(ROSA))
        assertNotNull(await { dao.findWhitelistEntry(ROSA) })
        assertEquals(context.getString(R.string.block_needs_settings_pin), ShadowToast.getTextOfLatestToast())

        tapBlockOnNotification(PLAIN)
        assertTrue(isBlocked(PLAIN))
    }

    /** A blocklist file can name a trusted caller, and taking one in deletes their entry like Block does. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp")
    fun `importing a blocklist asks for the PIN before the file picker opens`() {
        await {
            repo.addToWhitelist(ROSA, "caregiver", reminder = "What's the dog's name?")
            repo.setSettingsPin("2468")
        }
        composeRule.setContent { CallShieldTheme { BlocklistScreen(viewModel) } }
        tap(context.getString(R.string.blocklist_action_import))

        waitUntil { count(PIN_ENTRY_FIELD_TAG) > 0 || filePickers() > 0 }
        assertEquals("no file is picked before the PIN", 0, filePickers())

        enterPin()
        waitUntil { filePickers() == 1 }
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp")
    fun `importing a blocklist asks nothing when no trusted caller has anything to lose`() {
        await {
            repo.addToWhitelist(PLAIN, "pharmacy")
            repo.setSettingsPin("2468")
        }
        composeRule.setContent { CallShieldTheme { BlocklistScreen(viewModel) } }
        tap(context.getString(R.string.blocklist_action_import))

        waitUntil { filePickers() == 1 || count(PIN_ENTRY_FIELD_TAG) > 0 }
        assertEquals(0, count(PIN_ENTRY_FIELD_TAG))
    }

    /** The question went to the screen's own list, which is empty until the database answers. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp")
    fun `importing a blocklist before the trusted list has loaded still asks for the PIN`() {
        await {
            repo.addToWhitelist(ROSA, "caregiver", reminder = "What's the dog's name?")
            repo.setSettingsPin("2468")
        }
        withDatabaseBusy {
            composeRule.setContent { CallShieldTheme { BlocklistScreen(viewModel) } }
            tap(context.getString(R.string.blocklist_action_import))
            settle()
        }

        waitUntil { count(PIN_ENTRY_FIELD_TAG) > 0 || filePickers() > 0 }
        assertEquals("no file is picked before the PIN", 0, filePickers())
    }

    /** Looking the number up first left a gap, and a rotation in it lost a report's result and its Undo. */
    @Test
    fun `with no PIN set a block runs inside the tap`() {
        lateinit var guard: (Collection<String>, () -> Unit) -> Unit
        composeRule.setContent { guard = rememberBlockGuard(viewModel) }
        settle()

        var ran = false
        composeRule.runOnUiThread { guard(listOf(ROSA)) { ran = true } }
        assertTrue(ran)
    }

    /** The check outlived the screen, and a file picker opened for a screen that's gone throws. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp")
    fun `leaving the Blocklist right after Import opens nothing`() {
        await {
            repo.addToWhitelist(PLAIN, "pharmacy")
            repo.setSettingsPin("2468")
        }
        var shown by mutableStateOf(true)
        composeRule.setContent { CallShieldTheme { if (shown) BlocklistScreen(viewModel) } }
        waitUntil { viewModel.whitelistEntries.value.isNotEmpty() }
        settle()

        val thrown = mutableListOf<Throwable>()
        val thread = Thread.currentThread()
        val handler = thread.uncaughtExceptionHandler
        thread.setUncaughtExceptionHandler { _, e -> thrown += e }
        try {
            withDatabaseBusy {
                tap(context.getString(R.string.blocklist_action_import))
                shown = false
                settle()
            }
            assertFalse(await { repo.blockNeedsPin(listOf(PLAIN)) })
            settle()
        } finally {
            thread.setUncaughtExceptionHandler(handler)
        }

        assertEquals(emptyList<Throwable>(), thrown)
        assertEquals(0, filePickers())
    }

    @Test
    fun `leaving the screen right after Block still blocks`() {
        await { repo.setSettingsPin("2468") }
        lateinit var guard: (Collection<String>, () -> Unit) -> Unit
        var shown by mutableStateOf(true)
        composeRule.setContent { if (shown) guard = rememberBlockGuard(viewModel) }
        composeRule.waitForIdle()

        var ran = false
        withDatabaseBusy {
            composeRule.runOnUiThread { guard(listOf(PLAIN)) { ran = true } }
            settle()
            assertFalse("the check is still waiting", ran)
            shown = false
            composeRule.waitForIdle()
        }

        waitUntil { ran }
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp")
    fun `blocking for a while from the log asks for the PIN`() {
        reviveAndroidUiDispatcher()
        await { dao.insertBlockedCall(BlockedCall(number = ROSA, timestamp = System.currentTimeMillis() - 60_000L)) }
        assertTemporaryBlockAsks { BlockedLogScreen(viewModel) }
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp")
    fun `blocking for a while from Recent asks for the PIN`() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.READ_CALL_LOG)
        val call = RecentCall(number = ROSA, type = CallLog.Calls.INCOMING_TYPE, date = System.currentTimeMillis() - 60_000L, duration = 4)
        assertTemporaryBlockAsks { RecentCallsScreen(viewModel, loadCalls = { listOf(call) }) }
    }

    /** A caller let through for a while keeps their question, and a block for a while deletes that entry too. */
    private fun assertTemporaryBlockAsks(screen: @Composable () -> Unit) {
        await {
            repo.addToWhitelist(ROSA, "caregiver", expiresAt = System.currentTimeMillis() + 3_600_000L, reminder = "What's the dog's name?")
            repo.setSettingsPin("2468")
        }
        composeRule.setContent { CallShieldTheme { screen() } }
        val expand = hasContentDescription(context.getString(R.string.cd_expand))
        waitUntil { composeRule.onAllNodes(expand).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onAllNodes(expand)[0].performClick()
        tap(context.getString(R.string.temporary_decision_block))
        // The menu's durations are drawn by a TextView, so they have no text here. An hour is the first.
        val anHour = hasClickAction() and hasAnyAncestor(isPopup())
        waitUntil { composeRule.onAllNodes(anHour).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onAllNodes(anHour)[0].performClick()

        waitUntil { count(PIN_ENTRY_FIELD_TAG) > 0 || isBlocked(ROSA) }
        assertFalse("nothing is blocked before the PIN", isBlocked(ROSA))
        assertNotNull(await { dao.findWhitelistEntry(ROSA) })

        enterPin()
        waitUntil { isBlocked(ROSA) }
        assertNull(await { dao.findWhitelistEntry(ROSA) })
    }

    private fun enterPin() {
        composeRule.onNodeWithTag(PIN_ENTRY_FIELD_TAG).performTextInput("2468")
        composeRule.onNodeWithTag(PIN_ENTRY_SUBMIT_TAG).performClick()
    }

    private fun tap(label: String) {
        val button = hasText(label) and hasClickAction()
        waitUntil { composeRule.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onAllNodes(button)[0].performClick()
    }

    private var pickersOpened = 0

    private fun filePickers(): Int {
        val app = shadowOf(context as Application)
        generateSequence { app.nextStartedActivity }.forEach { if (it.action == Intent.ACTION_OPEN_DOCUMENT) pickersOpened++ }
        return pickersOpened
    }

    /** The receiver's work runs on the app's own scope, which only the real Application sets. */
    private fun tapBlockOnNotification(number: String) {
        val field = CallShieldApp::class.java.getDeclaredField("appScope").apply { isAccessible = true }
        val before: Any? = field.get(null)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        field.set(null, scope)
        try {
            val tap = Intent(NotificationHelper.ACTION_BLOCK).putExtra(NotificationHelper.EXTRA_NUMBER, number)
            SpamActionReceiver().onReceive(context, tap)
            await {
                scope.coroutineContext.job.children
                    .toList()
                    .joinAll()
            }
            shadowOf(Looper.getMainLooper()).idle()
        } finally {
            scope.cancel()
            field.set(null, before)
        }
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

    /** Runs [act] while another thread holds the database, so every query started in it waits. */
    private fun withDatabaseBusy(act: () -> Unit) {
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder =
            thread {
                fixture.sqlite.beginTransaction()
                held.countDown()
                release.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                fixture.sqlite.endTransaction()
            }
        assertTrue(held.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
        try {
            act()
        } finally {
            release.countDown()
            holder.join()
        }
    }

    private fun settle() =
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
            Thread.sleep(10)
        }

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
