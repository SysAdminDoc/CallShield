package com.sysadmindoc.callshield.ui.screens.settings

import android.app.Application
import android.content.Context
import android.os.Looper
import android.telephony.TelephonyManager
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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

/** The "Block international calls" switch: its countries, and what it does with no home country to go by. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class InternationalCallsSettingsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var viewModel: MainViewModel
    private var asked = 0

    @Before
    fun setUp() {
        setSim("us")
        fixture = IsolatedRepositoryFixture(context)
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
        fixture.close()
        setSim("")
    }

    private fun setSim(country: String) {
        val telephony = shadowOf(context.getSystemService(TelephonyManager::class.java))
        telephony.setSimCountryIso(country)
        telephony.setNetworkCountryIso("")
        PhoneIdentityCanonicalizer.resetCacheForTests()
    }

    @Test
    fun `it is off by default and turns on with a SIM`() {
        show()
        composeRule.onNodeWithTag(BLOCK_INTERNATIONAL_TAG).assertIsOff().performClick()
        waitFor { viewModel.blockInternationalEnabled.value }

        composeRule.onNodeWithTag(BLOCK_INTERNATIONAL_TAG).assertIsOn()
        composeRule.onNodeWithText(text(R.string.settings_international_allowed)).assertExists()
        assertEquals(0, count(text(R.string.settings_block_international_no_home)))
        assertEquals(0, count(text(R.string.settings_block_international_paused)))
    }

    @Test
    fun `with no country to go by it stays off, says why and saves nothing`() {
        setSim("")
        show()
        composeRule.onNodeWithTag(BLOCK_INTERNATIONAL_TAG).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BLOCK_INTERNATIONAL_TAG).assertIsOff()
        composeRule.onNodeWithText(text(R.string.settings_block_international_needs_home)).assertExists()
        assertTrue(SpamRepository.KEY_BLOCK_INTERNATIONAL !in preferences().asMap())
    }

    @Test
    fun `already on, it says when it blocks nothing for lack of a SIM`() {
        setSim("")
        await { fixture.repository.setBlockInternational(true) }
        show()
        waitFor { viewModel.blockInternationalEnabled.value }

        composeRule.onNodeWithText(text(R.string.settings_block_international_no_home)).assertExists()
        // It can still be turned off.
        composeRule.onNodeWithTag(BLOCK_INTERNATIONAL_TAG).assertIsOn().performClick()
        waitFor { !viewModel.blockInternationalEnabled.value }
        assertEquals(0, count(text(R.string.settings_block_international_no_home)))
    }

    @Test
    fun `on without contacts access it says it's paused and offers the permission`() {
        await { fixture.repository.setBlockInternational(true) }
        show(contacts = false)
        waitFor { viewModel.blockInternationalEnabled.value }

        composeRule.onNodeWithText(text(R.string.settings_block_international_paused)).assertExists()
        composeRule.onNodeWithText(text(R.string.contacts_only_allow)).performClick()
        assertEquals(1, asked)

        composeRule.onNodeWithTag(BLOCK_INTERNATIONAL_TAG).performClick()
        waitFor { !viewModel.blockInternationalEnabled.value }
        assertEquals("nothing to pause while it's off", 0, count(text(R.string.settings_block_international_paused)))
    }

    @Test
    fun `picking countries names them and saves their codes`() {
        await { fixture.repository.setBlockInternational(true) }
        show()
        waitFor { viewModel.blockInternationalEnabled.value }
        composeRule.onNodeWithText(text(R.string.settings_international_allowed_none)).assertExists()
        composeRule.onNodeWithText(text(R.string.settings_international_allowed)).performClick()

        val field = composeRule.onNodeWithTag(INTERNATIONAL_ALLOWED_TAG)
        field.performTextReplacement("+52, NY")
        composeRule.onNodeWithText(text(R.string.international_allowed_unknown, "NY")).assertExists()
        composeRule.onNodeWithText(text(R.string.settings_save)).assertIsNotEnabled()

        field.performTextReplacement("+52, +1 876")
        composeRule.onNodeWithText(text(R.string.international_allowed_names, "Mexico, Jamaica")).assertExists()
        composeRule.onNodeWithText(text(R.string.settings_save)).performScrollTo().performClick()
        waitFor { viewModel.internationalAllowed.value.isNotEmpty() }

        assertEquals(setOf("+52", "+1876"), preferences()[SpamRepository.KEY_INTERNATIONAL_ALLOWED])
    }

    private fun show(contacts: Boolean = true) {
        composeRule.setContent { CallShieldTheme { Column { InternationalCallsSettings(viewModel, contacts) { asked++ } } } }
    }

    private fun text(
        id: Int,
        vararg args: Any,
    ): String = context.getString(id, *args)

    private fun count(label: String): Int = composeRule.onAllNodes(hasText(label)).fetchSemanticsNodes().size

    private fun preferences(): Preferences = await { fixture.settingsStore.data.first() }

    private fun waitFor(condition: () -> Boolean) {
        composeRule.waitUntil(TIMEOUT_MS) {
            // The save finishes on the main looper, which a wait without a Compose query never runs.
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
        composeRule.waitForIdle()
    }

    /** Off the main thread, which DataStore's own Main collectors need while this waits. */
    private fun <T> await(block: suspend () -> T): T {
        val result = CoroutineScope(Dispatchers.IO).async { block() }
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!result.isCompleted) {
            if (System.currentTimeMillis() >= deadline) {
                result.cancel()
                error("The call didn't finish")
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return runBlocking { result.await() }
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L
    }
}
