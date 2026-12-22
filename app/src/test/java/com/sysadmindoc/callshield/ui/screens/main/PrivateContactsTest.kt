package com.sysadmindoc.callshield.ui.screens.main

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.telephony.TelephonyManager
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.FakeFieldCipher
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.PrivateText
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.ui.ACTION_OPEN_PRIVATE_CONTACTS
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.launchTab
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import com.sysadmindoc.callshield.ui.toLaunchRequest
import com.sysadmindoc.callshield.ui.trustedListRequestId
import kotlinx.coroutines.flow.first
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
import org.xmlpull.v1.XmlPullParser

/**
 * #55: the trusted list doubles as a private contact list, kept encrypted, with
 * its own launcher shortcut. Search reads the names in memory, since the
 * database only holds them sealed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class PrivateContactsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var viewModel: MainViewModel

    @Before
    fun setUp() {
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso("us")
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        PrivateText.useCipherForTest(FakeFieldCipher())
        fixture = IsolatedRepositoryFixture(context)
        runBlocking {
            fixture.repository.addToWhitelist(CAREGIVER, "weekday mornings", name = "Rosa")
            fixture.repository.addToWhitelist(OFFICE, "front desk", name = "Dr. Lee")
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
    }

    @After
    fun tearDown() {
        ViewModelStore().apply { put("viewModel", viewModel) }.clear()
        shadowOf(Looper.getMainLooper()).idle()
        fixture.close()
        PrivateText.useCipherForTest(null)
    }

    @Test
    fun `the launcher offers a Private contacts shortcut into the app`() {
        val parser = context.resources.getXml(R.xml.shortcuts)
        val actions = mutableListOf<String>()
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG && parser.name == "intent") {
                actions += parser.getAttributeValue(ANDROID_NS, "action")
                assertEquals("com.sysadmindoc.callshield.ui.MainActivity", parser.getAttributeValue(ANDROID_NS, "targetClass"))
            }
        }

        assertTrue(actions.toString(), ACTION_OPEN_PRIVATE_CONTACTS in actions)
    }

    @Test
    fun `the shortcut opens the trusted list, name first with the number and note`() {
        val request = Intent(ACTION_OPEN_PRIVATE_CONTACTS).toLaunchRequest(nextId = 5)

        assertEquals(ACTION_OPEN_PRIVATE_CONTACTS, request.shortcutAction)
        assertEquals(3, launchTab(request.shortcutAction))
        assertEquals(5, request.trustedListRequestId())

        composeRule.setContent { CallShieldTheme { BlocklistScreen(viewModel, trustedListRequestId = request.trustedListRequestId()) } }

        awaitRow("Rosa")
        assertEquals(1, rows("weekday mornings"))
        assertEquals(1, rows("Dr. Lee"))
        awaitText(context.getString(R.string.trusted_private_note))
        // What the screen shows plain is sealed in the database.
        assertTrue(runBlocking { fixture.dao.getAllWhitelist().first() }.all { PrivateText.isSealed(it.name) })
    }

    @Test
    fun `search finds a caller by the name kept encrypted, the number or the note`() {
        composeRule.setContent { CallShieldTheme { BlocklistScreen(viewModel, trustedListRequestId = 1) } }
        awaitRow("Rosa")

        search("ros")
        awaitRowGone("Dr. Lee")
        assertEquals(1, rows("Rosa"))

        search("front")
        awaitRowGone("Rosa")
        assertEquals(1, rows("Dr. Lee"))

        search("212-555-0101")
        awaitRowGone("Dr. Lee")
        assertEquals(1, rows("Rosa"))

        search("nobody")
        awaitText(context.getString(R.string.trusted_search_none, "nobody"))
    }

    /** #53: the question is how the user tells the caller is real, and removing the entry took it away with no PIN. */
    @Test
    fun `removing a trusted number with a question asks the Settings PIN, one without doesn't`() {
        runBlocking {
            fixture.repository.setSettingsPin("2468")
            fixture.repository.addToWhitelist(CAREGIVER, "weekday mornings", name = "Rosa", reminder = "What's the dog's name?")
        }
        composeRule.setContent { CallShieldTheme { BlocklistScreen(viewModel, trustedListRequestId = 1) } }
        awaitRow("the dog's name")

        search("Dr. Lee")
        awaitRowGone("Rosa")
        composeRule.onNodeWithContentDescription(context.getString(R.string.cd_remove)).performClick()
        awaitRowGone("Dr. Lee")

        search("Rosa")
        awaitRow("Rosa")
        composeRule.onNodeWithContentDescription(context.getString(R.string.cd_remove)).performClick()
        awaitText(context.getString(R.string.pin_entry_protection))

        assertEquals(listOf(CAREGIVER), runBlocking { trusted() }.map { it.number })
    }

    private suspend fun trusted() = fixture.dao.getAllWhitelist().first()

    private fun search(query: String) {
        composeRule.onNodeWithTag(TRUSTED_SEARCH_TAG).performTextClearance()
        composeRule.onNodeWithTag(TRUSTED_SEARCH_TAG).performTextInput(query)
    }

    private fun rows(text: String): Int =
        composeRule
            .onAllNodes(hasTestTag(BLOCKLIST_SELECTABLE_ROW_TAG) and hasText(text, substring = true), useUnmergedTree = false)
            .fetchSemanticsNodes()
            .size

    private fun awaitRow(text: String) {
        composeRule.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            rows(text) > 0
        }
    }

    private fun awaitRowGone(text: String) {
        composeRule.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            rows(text) == 0
        }
    }

    private fun awaitText(text: String) {
        composeRule.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        const val CAREGIVER = "+12125550101"
        const val OFFICE = "+15552345678"
        const val TIMEOUT_MS = 10_000L
    }
}
