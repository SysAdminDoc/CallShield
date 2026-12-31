package com.sysadmindoc.callshield.ui.screens.main

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Looper
import android.telephony.TelephonyManager
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import java.io.File

/** #79: the Keywords tab imports and exports lists the way the Trusted tab does, and an import can be undone. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class KeywordImportScreenTest {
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

    @Test
    fun `an empty list offers Import, and Export comes with the first keyword`() {
        show()
        assertEquals(1, count(string(R.string.blocklist_action_import)))
        assertEquals(0, count(string(R.string.blocklist_action_export)))

        runBlocking { fixture.repository.addKeywordRule("alfândega") }
        await { count(string(R.string.blocklist_action_export)) == 1 }
        assertEquals(1, count(string(R.string.blocklist_action_import)))

        composeRule.onNodeWithText(string(R.string.blocklist_action_export)).performClick()
        listOf(R.string.trusted_export_csv, R.string.trusted_export_json, R.string.keyword_export_txt).forEach {
            assertEquals(string(it), 1, count(string(it)))
        }
    }

    @Test
    fun `an import says what it added and Undo takes it out again`() {
        runBlocking { fixture.repository.addKeywordRule("banco") }
        val file = File(context.cacheDir, "lista.txt").apply { writeText("banco\nalfândega\noperação\n") }
        show()

        viewModel.importKeywords(Uri.fromFile(file))
        await { count("Added 2 keywords, 1 already in your list") == 1 }
        assertEquals(setOf("banco", "alfândega", "operação"), keywords())

        composeRule.onNodeWithText(string(R.string.blocklist_undo)).performClick()
        await { keywords() == setOf("banco") && viewModel.keywordImport.value == null }
    }

    @Test
    fun `an import that adds nothing offers no Undo`() {
        val file = File(context.cacheDir, "lista.txt").apply { writeText("# nothing here\n") }
        show()

        viewModel.importKeywords(Uri.fromFile(file))
        await { count(string(R.string.keyword_import_empty)) == 1 }

        assertEquals(0, count(string(R.string.blocklist_undo)))
    }

    private fun show() {
        composeRule.setContent { CallShieldTheme { BlocklistScreen(viewModel) } }
        composeRule.onNodeWithText(string(R.string.blocklist_tab_keywords_short)).performScrollTo().performClick()
    }

    private fun keywords() = runBlocking { fixture.dao.getAllKeywordRules().first() }.mapTo(HashSet()) { it.keyword }

    private fun string(id: Int) = context.getString(id)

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
