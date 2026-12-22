package com.sysadmindoc.callshield.ui.screens.settings

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Locale
import androidx.work.Configuration as WorkConfiguration

/** #53: the guide behind the Senior care and Caregiver cards, read the way someone deciding what to turn on reads it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class FeatureGuideTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var viewModel: MainViewModel

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            WorkConfiguration.Builder().setExecutor(SynchronousExecutor()).build(),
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
    fun `the Senior care card offers the guide before anything is turned on`() {
        show { SeniorCareSettings(viewModel, notificationAccessGranted = true, notificationsGranted = true, onEnableNotifications = {}) }

        openGuide()

        guideShowsEveryEntry()
    }

    @Test
    fun `the Caregiver card offers the guide too`() {
        show { CaregiverSettings(viewModel, contactsPermissionGranted = true, allowContacts = {}, notificationsGranted = true, onEnableNotifications = {}) }

        openGuide()

        guideShowsEveryEntry()
    }

    @Test
    fun `every switch the guide explains is in the Senior care or Caregiver card`() {
        await { fixture.repository.setSeniorCareEnabled(true) }
        show {
            SeniorCareSettings(viewModel, notificationAccessGranted = true, notificationsGranted = true, onEnableNotifications = {})
            CaregiverSettings(viewModel, contactsPermissionGranted = true, allowContacts = {}, notificationsGranted = true, onEnableNotifications = {})
        }
        composeRule.waitUntil(TIMEOUT_MS) { texts(R.string.settings_senior_speak_caller) > 0 }

        val rows = FeatureGuide.entries.flatMap { it.rows }
        assertTrue(rows.isNotEmpty())
        rows.forEach { label -> assertTrue("no ${context.getString(label)} switch to find", texts(label) > 0) }
        // One row in each card, so Senior care on shows it at the bottom too.
        assertEquals(2, composeRule.onAllNodes(hasTestTag(FEATURE_GUIDE_ROW_TAG)).fetchSemanticsNodes().size)
    }

    @Test
    fun `each feature says what it's for, when it helps and when it gets in the way, in every language`() {
        val english = lines(Locale.US)
        assertEquals("one title per feature", english.size, english.map { it.first() }.toSet().size)
        english.forEach { entry ->
            assertTrue("blank line in ${entry.first()}", entry.none { it.isBlank() })
            assertEquals("${entry.first()} repeats itself", entry.size, entry.toSet().size)
        }
        listOf("es", "pt-BR", "tr", "zh-CN").forEach { tag ->
            val translated = lines(Locale.forLanguageTag(tag))
            translated.zip(english).forEach { (theirs, ours) ->
                assertTrue("$tag: blank line in ${ours.first()}", theirs.none { it.isBlank() })
                // The three lines are this guide's own; the titles may be a switch's English-looking name.
                theirs.drop(1).zip(ours.drop(1)).forEach { (line, original) -> assertNotEquals("$tag left it in English", original, line) }
            }
        }
    }

    @Test
    fun `before Android 12 the two call-control features say so, as their switches do`() {
        val note = context.getString(R.string.settings_senior_speaker_needs_android_12)
        composeRule.setContent { CallShieldTheme { FeatureGuideSheet(onDismiss = {}, android12 = false) } }
        composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(hasTestTag(FEATURE_GUIDE_SHEET_TAG)).fetchSemanticsNodes().isNotEmpty() }

        assertEquals(2, composeRule.onAllNodes(hasText(note)).fetchSemanticsNodes().size)
        assertEquals(2, FeatureGuide.entries.count { it.needsAndroid12 })
        assertEquals(
            listOf(R.string.settings_outgoing_ring_timeout, R.string.settings_senior_speaker_on_answer),
            FeatureGuide.entries.filter { it.needsAndroid12 }.map { it.title },
        )
    }

    @Test
    fun `on Android 12 and up the note stays away`() {
        val note = context.getString(R.string.settings_senior_speaker_needs_android_12)
        composeRule.setContent { CallShieldTheme { FeatureGuideSheet(onDismiss = {}, android12 = true) } }
        composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(hasTestTag(FEATURE_GUIDE_SHEET_TAG)).fetchSemanticsNodes().isNotEmpty() }

        assertEquals(0, composeRule.onAllNodes(hasText(note)).fetchSemanticsNodes().size)
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        composeRule.setContent { CallShieldTheme { Column(Modifier.verticalScroll(rememberScrollState())) { content() } } }
        composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(hasTestTag(FEATURE_GUIDE_ROW_TAG)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun openGuide() {
        composeRule.onNodeWithTag(FEATURE_GUIDE_ROW_TAG).performScrollTo().performClick()
        composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(hasTestTag(FEATURE_GUIDE_SHEET_TAG)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun guideShowsEveryEntry() {
        val inGuide = hasAnyAncestor(hasTestTag(FEATURE_GUIDE_SHEET_TAG))
        FeatureGuide.entries.forEach { entry ->
            listOf(entry.title, entry.forWhat, entry.helps, entry.inTheWay).forEach { line ->
                val found = composeRule.onAllNodes(hasText(context.getString(line)) and inGuide).fetchSemanticsNodes().size
                assertTrue("${context.getString(line)} isn't in the guide", found > 0)
            }
        }
    }

    /** Each entry's title and three lines in [locale]. */
    private fun lines(locale: Locale): List<List<String>> {
        val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
        val localized = context.createConfigurationContext(config)
        return FeatureGuide.entries.map { entry ->
            listOf(entry.title, entry.forWhat, entry.helps, entry.inTheWay).map(localized::getString)
        }
    }

    private fun texts(res: Int): Int = composeRule.onAllNodes(hasText(context.getString(res))).fetchSemanticsNodes().size

    /** Off the main thread, with the main looper kept moving (ProtectionHoldTest.await). */
    private fun <T> await(block: suspend () -> T): T {
        val result = CoroutineScope(Dispatchers.IO).async { block() }
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!result.isCompleted) {
            if (System.currentTimeMillis() >= deadline) {
                result.cancel()
                error("The store didn't answer")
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
