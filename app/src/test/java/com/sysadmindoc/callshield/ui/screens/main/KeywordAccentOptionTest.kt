package com.sysadmindoc.callshield.ui.screens.main

import android.app.Application
import android.content.Context
import android.os.Looper
import android.telephony.TelephonyManager
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** #79: Ignore accents in the Add keyword dialog reaches the saved rule, and the rule's row shows it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class KeywordAccentOptionTest {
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
        ViewModelStore().apply { put("viewModel", viewModel) }.clear()
        shadowOf(Looper.getMainLooper()).idle()
        fixture.close()
    }

    // Under Robolectric a dialog with a text field never settles on the 411x891 screen the test below uses.
    @Test
    @Config(qualifiers = "en-rUS")
    fun `the option in the dialog reaches the rule`() {
        show()

        add("alfândega", ignoreAccents = true)
        add("operação", ignoreAccents = false)

        assertEquals(mapOf("alfândega" to true, "operação" to false), rules())
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp")
    fun `only the row of a rule that ignores accents says so`() {
        runBlocking {
            fixture.repository.addKeywordRule("alfândega", ignoreAccents = true)
            fixture.repository.addKeywordRule("operação")
        }
        show()

        await { count("\"alfândega\"") == 1 && count("\"operação\"") == 1 }

        assertEquals(1, count(context.getString(R.string.blocklist_ignores_accents)))
    }

    private fun show() {
        composeRule.setContent { CallShieldTheme { BlocklistScreen(viewModel) } }
        composeRule.onNodeWithText(context.getString(R.string.blocklist_tab_keywords_short)).performScrollTo().performClick()
    }

    private fun add(
        keyword: String,
        ignoreAccents: Boolean,
    ) {
        composeRule.onNodeWithText(context.getString(R.string.blocklist_action_add_keyword)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.dialog_keyword)).performTextInput(keyword)
        if (ignoreAccents) composeRule.onNodeWithText(context.getString(R.string.blocklist_ignore_accents)).performScrollTo().performClick()
        // The preset card behind the dialog has an Add button too.
        composeRule.onNode(hasText(context.getString(R.string.dialog_add)) and hasAnyAncestor(isDialog())).performClick()
        await { keyword in rules() }
    }

    private fun rules() = runBlocking { fixture.dao.getAllKeywordRules().first() }.associate { it.keyword to it.ignoreAccents }

    private fun count(text: String) = composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    private fun await(condition: () -> Boolean) =
        composeRule.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
