package com.sysadmindoc.callshield.ui.screens.settings

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #62: a search field at the top of Settings finds a setting by its title,
 * description or related words on either tab, in any case and with or
 * without accents, and a result opens the right tab at that row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class SettingsSearchTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var fixture: IsolatedRepositoryFixture? = null

    @After
    fun tearDown() {
        fixture?.close()
    }

    @Test
    fun `folding drops case and accents, Turkish dotted and dotless i included`() {
        assertEquals("contrasena", SettingsSearch.fold("Contraseña"))
        assertEquals("buzon de voz", SettingsSearch.fold("BUZÓN de Voz"))
        assertEquals("sesli", SettingsSearch.fold("SESL" + Char(0x0130)))
        assertEquals("kisi", SettingsSearch.fold("k" + Char(0x0131) + "si"))
    }

    @Test
    fun `a search matches titles, descriptions, related words, cards and tabs`() {
        assertEquals("KEY_SILENT_VOICEMAIL", ids("Silent VOICEMAIL").first())
        assertTrue("description", "KEY_BLOCK_UNKNOWN" in ids("hidden caller"))
        assertTrue("related words", "KEY_TIME_BLOCK" in ids("start"))
        assertTrue("card", "KEY_AUTO_CLEANUP" in ids("log cleanup"))
        assertTrue("every word must match", ids("voicemail zebra").isEmpty())
        assertTrue(ids("   ").isEmpty())
    }

    @Test
    fun `a result names its tab and card, and title matches come first`() {
        val hits = SettingsSearch.search("quiet hours", context.resources)

        assertEquals("KEY_TIME_BLOCK", hits.first().entry.id)
        assertEquals("Advanced > Quiet hours", hits.first().path)
        assertEquals("Block unknowns during quiet hours", hits.first().title)
    }

    /** A result shows its description as it is, so a "%1$d" in one would reach the screen. */
    @Test
    fun `no result has a gap for a number or a name`() {
        val withGap =
            SettingsSearchIndex.entries.filter { entry ->
                (listOfNotNull(entry.title, entry.description, entry.card) + entry.keywords).any { Regex("%\\d*\\$?[sd]") in context.getString(it) }
            }
        assertEquals(emptyList<String>(), withGap.map { it.id })
    }

    @Test
    @Config(qualifiers = "es-w411dp-h891dp")
    fun `a translation is searched, without its accents or case`() {
        assertTrue("KEY_SILENT_VOICEMAIL" in ids("BUZON silencioso"))
    }

    @Test
    @Config(qualifiers = "tr-w411dp-h891dp")
    fun `Turkish capitals find their lower case letters`() {
        assertTrue("KEY_SILENT_VOICEMAIL" in ids("SESL" + Char(0x0130) + " MESAJ"))
    }

    @Test
    fun `typing swaps the page for results, and clearing brings it back`() {
        show()
        composeRule.onNodeWithTag(SETTINGS_SEARCH_FIELD_TAG).performTextInput("voicemail")

        composeRule.onNodeWithTag(SETTINGS_SEARCH_RESULT_TAG_PREFIX + "KEY_SILENT_VOICEMAIL").assertExists()
        assertTrue(composeRule.onAllNodesWithText("Advanced > When a call is blocked").fetchSemanticsNodes().isNotEmpty())
        assertEquals("the page is hidden", 0, tagged(SETTINGS_BASIC_TAB_TAG))

        composeRule.onNodeWithTag(SETTINGS_SEARCH_CLEAR_TAG).performClick()

        assertEquals(0, tagged(SETTINGS_SEARCH_RESULT_TAG_PREFIX + "KEY_SILENT_VOICEMAIL"))
        assertEquals("the page is back", 1, tagged(SETTINGS_BASIC_TAB_TAG))
        composeRule.onNodeWithTag(SETTINGS_BASIC_TAB_TAG).assertIsSelected()
    }

    @Test
    fun `nothing found is one plain line`() {
        show()
        composeRule.onNodeWithTag(SETTINGS_SEARCH_FIELD_TAG).performTextInput("zebra")

        composeRule.onNodeWithText("No setting matches “zebra”.").assertExists()
    }

    @Test
    fun `a result opens its tab, scrolls to its row and lights it up for a moment`() {
        show()
        composeRule.onNodeWithTag(SETTINGS_SEARCH_FIELD_TAG).performTextInput("auto-cleanup")
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false

        composeRule.onNodeWithTag(SETTINGS_SEARCH_RESULT_TAG_PREFIX + "KEY_AUTO_CLEANUP").performClick()
        var lit = false
        repeat(STEPS) {
            composeRule.mainClock.advanceTimeBy(STEP_MS)
            if (highlighted() > 0 && !lit) {
                lit = true
                composeRule.onNode(SemanticsMatcher.expectValue(SettingsSearchHighlighted, true)).assertIsDisplayed()
                composeRule.onNode(SemanticsMatcher.expectValue(SettingsSearchHighlighted, true) and hasText(context.getString(R.string.settings_auto_cleanup))).assertExists()
            }
        }
        assertTrue("the row never lit up", lit)
        composeRule.onNodeWithTag(SETTINGS_ADVANCED_TAB_TAG).assertIsSelected()
        assertEquals("the search was cleared", 0, tagged(SETTINGS_SEARCH_RESULT_TAG_PREFIX + "KEY_AUTO_CLEANUP"))

        composeRule.mainClock.advanceTimeBy(SETTINGS_SEARCH_TARGET_MS + STEP_MS)
        assertEquals("the light goes out", 0, highlighted())
        composeRule.mainClock.autoAdvance = true
    }

    @Test
    fun `buttons and links that store nothing are found too`() {
        assertTrue("KEEP_INSTALLED" in ids(context.getString(R.string.settings_keep_installed)))
        assertTrue("FEATURE_GUIDE" in ids(context.getString(R.string.feature_guide_title)))
        assertTrue("RUN_SETUP_AGAIN" in ids(context.getString(R.string.settings_run_setup_again)))
        assertTrue("ACCESS_STATUS" in ids(context.getString(R.string.settings_permissions_access)))
        assertTrue("EXPORT_CSV" in ids(context.getString(R.string.settings_export_csv)))
        assertTrue("EXPORT_REDRESS_CSV" in ids(context.getString(R.string.settings_export_redress_csv)))
        assertTrue("EXPORT_RAW_SMS_CSV" in ids(context.getString(R.string.settings_export_raw_sms_csv)))
        // Only on screen in strict offline mode, right under its switch.
        assertTrue("KEY_STRICT_OFFLINE" in ids(context.getString(R.string.settings_update_lists_once)))
    }

    @Test
    fun `an export button found by search lights up`() {
        assertLightsUp(context.getString(R.string.settings_export_redress_csv), "EXPORT_REDRESS_CSV")
    }

    @Test
    fun `Run setup again found by search lights its card's heading`() {
        assertLightsUp(context.getString(R.string.settings_run_setup_again), "RUN_SETUP_AGAIN")
    }

    /** Its row is hidden while Senior care is off, so the pick used to end on the card's heading. */
    @Test
    fun `a Senior care setting found while it's off lights the switch that shows it`() {
        assertLightsUp(context.getString(R.string.settings_senior_strong_vibration), "KEY_SENIOR_STRONG_VIBRATION", context.getString(R.string.settings_senior_care_toggle))
    }

    /** Message notification screening is on from the start, so its button is there to light. */
    @Test
    fun `the screened apps button found by search lights up itself`() {
        val sources = context.getString(R.string.settings_notification_screening_sources)
        assertLightsUp(sources, "KEY_NOTIFICATION_SCREENING_PACKAGES", sources)
    }

    @Test
    fun `the screened apps button found by search lights its switch while that's off`() {
        assertLightsUp(
            context.getString(R.string.settings_notification_screening_sources),
            "KEY_NOTIFICATION_SCREENING_PACKAGES",
            context.getString(R.string.settings_rcs_filter),
        ) { setRcsFilter(false) }
    }

    @Test
    fun `the trusted sources button found by search lights up itself`() {
        val sources = context.getString(R.string.settings_push_alert_sources)
        assertLightsUp(sources, "KEY_PUSH_ALERT_DISABLED", sources)
    }

    @Test
    fun `meeting apps found while meeting mode is off light its switch`() {
        assertLightsUp(text(R.string.settings_meeting_mode_apps), "KEY_MEETING_MODE_APPS", text(R.string.settings_meeting_mode_toggle))
    }

    @Test
    fun `meeting apps found while meeting mode is on light their own button`() {
        assertLightsUp(text(R.string.settings_meeting_mode_apps), "KEY_MEETING_MODE_APPS", text(R.string.settings_meeting_mode_apps)) { setMeetingMode(true) }
    }

    @Test
    fun `the calendar half of meeting mode lights the meeting mode switch while that's off`() {
        assertLightsUp(text(R.string.settings_meeting_mode_calendar), "KEY_MEETING_MODE_CALENDAR", text(R.string.settings_meeting_mode_toggle))
    }

    @Test
    fun `contact groups light Trust contacts while that's off`() {
        val groups = SettingsSearchIndex.entries.single { it.id == "KEY_SELECTED_CONTACT_GROUPS" }
        assertLightsUp(text(groups.title), groups.id, text(R.string.settings_contact_whitelist)) { setContactWhitelist(false) }
    }

    @Test
    fun `the trusted person lights the call time limit while that's off`() {
        val person = SettingsSearchIndex.entries.single { it.id == "TRUSTED_PERSON" }
        assertLightsUp(text(person.title), person.id, text(R.string.settings_call_time_limit))
    }

    @Test
    fun `the strict rule for unknown callers lights the call time limit while that's off`() {
        val strict = SettingsSearchIndex.entries.single { it.id == "KEY_CALL_TIME_LIMIT_STRICT_UNKNOWN" }
        assertLightsUp(text(strict.title), strict.id, text(R.string.settings_call_time_limit))
    }

    @Test
    fun `how rejected calls show up lights silent voicemail while that's on`() {
        assertLightsUp(text(R.string.settings_hard_block_style), "KEY_HARD_BLOCK_STYLE", text(R.string.settings_silent_voicemail)) { setSilentVoicemail(true) }
    }

    /** Two switches hide it, and the one to turn on next is the nearer. */
    @Test
    fun `varied reminders light the missed call switch while Senior care is on`() {
        assertLightsUp(
            text(R.string.settings_senior_vary_reminders),
            "KEY_SENIOR_VARY_REMINDERS",
            text(R.string.settings_senior_missed_call_reminders),
        ) { updateSeniorCare { it.copy(enabled = true, missedCallReminders = false) } }
    }

    @Test
    fun `varied reminders light the Senior care switch while that's off`() {
        assertLightsUp(text(R.string.settings_senior_vary_reminders), "KEY_SENIOR_VARY_REMINDERS", text(R.string.settings_senior_care_toggle))
    }

    /** #65 */
    @Test
    fun `the reminder recording is found by its title and by what it's for`() {
        assertEquals("KEY_SENIOR_REMINDER_RECORDING", ids(text(R.string.settings_senior_reminder_recording)).first())
        assertTrue("KEY_SENIOR_REMINDER_RECORDING" in ids("familiar voice"))
    }

    @Test
    fun `the reminder recording found by search lights up its own row`() {
        val title = text(R.string.settings_senior_reminder_recording)
        assertLightsUp(title, "KEY_SENIOR_REMINDER_RECORDING", title) { updateSeniorCare { it.copy(enabled = true, missedCallReminders = true) } }
    }

    @Test
    fun `the reminder recording lights the missed call switch while that's off`() {
        assertLightsUp(
            text(R.string.settings_senior_reminder_recording),
            "KEY_SENIOR_REMINDER_RECORDING",
            text(R.string.settings_senior_missed_call_reminders),
        ) { updateSeniorCare { it.copy(enabled = true, missedCallReminders = false) } }
    }

    /** Senior care can go off, or its missed call switch with it, while the pick is still live. */
    @Test
    fun `the light moves out when the nearer switch goes`() {
        assertLightMoves(from = R.string.settings_senior_missed_call_reminders, to = R.string.settings_senior_care_toggle, seniorCare = true)
    }

    @Test
    fun `the light moves in when a nearer switch comes`() {
        assertLightMoves(from = R.string.settings_senior_care_toggle, to = R.string.settings_senior_missed_call_reminders, seniorCare = false)
    }

    /** Picks "varied reminders" with Senior care on or off, then turns it the other way once the first switch is lit. */
    private fun assertLightMoves(
        from: Int,
        to: Int,
        seniorCare: Boolean,
    ) {
        show { updateSeniorCare { it.copy(enabled = seniorCare, missedCallReminders = false) } }
        composeRule.onNodeWithTag(SETTINGS_SEARCH_FIELD_TAG).performTextInput(text(R.string.settings_senior_vary_reminders))
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag(SETTINGS_SEARCH_RESULT_TAG_PREFIX + "KEY_SENIOR_VARY_REMINDERS").performClick()
        // The saved settings land after the screen, so the first light has to hold for a moment.
        assertTrue("\"${text(from)}\" never lit up", advanceUntil { rowLit(from) && !rowLit(to) })
        repeat(3) { composeRule.mainClock.advanceTimeBy(STEP_MS) }

        val saved = CoroutineScope(Dispatchers.IO).async { requireNotNull(fixture).repository.updateSeniorCare { it.copy(enabled = !seniorCare) } }
        while (!saved.isCompleted) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }

        assertTrue("the light never moved to \"${text(to)}\"", advanceUntil { rowLit(to) && !rowLit(from) })
        composeRule.mainClock.autoAdvance = true
    }

    /** Steps the clock by less than a pick stays live. The settings flow answers in real time, so each step gives it some. */
    private fun advanceUntil(condition: () -> Boolean): Boolean {
        repeat(STEPS / 3) {
            composeRule.mainClock.advanceTimeBy(STEP_MS)
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return true
        }
        return false
    }

    private fun rowLit(title: Int): Boolean {
        val row = SemanticsMatcher.expectValue(SettingsSearchHighlighted, true) and hasText(text(title))
        return composeRule.onAllNodes(row).fetchSemanticsNodes().isNotEmpty()
    }

    private fun text(id: Int) = context.getString(id)

    private fun assertLightsUp(
        query: String,
        id: String,
        rowText: String? = null,
        prepare: suspend SpamRepository.() -> Unit = {},
    ) {
        show(prepare)
        composeRule.onNodeWithTag(SETTINGS_SEARCH_FIELD_TAG).performTextInput(query)
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false

        composeRule.onNodeWithTag(SETTINGS_SEARCH_RESULT_TAG_PREFIX + id).performClick()
        var lit = false
        var rowLit = false
        repeat(STEPS) {
            composeRule.mainClock.advanceTimeBy(STEP_MS)
            if (highlighted() > 0 && !lit) {
                lit = true
                composeRule.onNode(SemanticsMatcher.expectValue(SettingsSearchHighlighted, true)).assertIsDisplayed()
            }
            // The heading may take the light for the frame before its row is found, so the last lit frame counts.
            if (rowText != null && highlighted() > 0) {
                // A row of several controls holds its title; a switch or button row is merged into one.
                val row = SemanticsMatcher.expectValue(SettingsSearchHighlighted, true) and (hasText(rowText) or hasAnyDescendant(hasText(rowText)))
                rowLit = composeRule.onAllNodes(row).fetchSemanticsNodes().isNotEmpty()
            }
        }
        assertTrue("$id never lit up", lit)
        if (rowText != null) assertTrue("the light didn't stay on \"$rowText\"", rowLit)
        composeRule.mainClock.autoAdvance = true
    }

    @Test
    fun `a result for a field without its own row lands on its card's heading`() {
        show()
        composeRule.onNodeWithTag(SETTINGS_SEARCH_FIELD_TAG).performTextInput("feed mirror")
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false

        composeRule.onNodeWithTag(SETTINGS_SEARCH_RESULT_TAG_PREFIX + "KEY_FEED_MIRROR_URL").performClick()
        var lit = false
        repeat(STEPS) {
            composeRule.mainClock.advanceTimeBy(STEP_MS)
            if (highlighted() > 0 && !lit) {
                lit = true
                composeRule.onNode(SemanticsMatcher.expectValue(SettingsSearchHighlighted, true)).assertIsDisplayed()
            }
        }
        assertTrue("the card heading never lit up", lit)
        composeRule.mainClock.autoAdvance = true
    }

    private fun ids(query: String): List<String> = SettingsSearch.search(query, context.resources).map { it.entry.id }

    private fun tagged(tag: String): Int = composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size

    private fun highlighted(): Int =
        composeRule
            .onAllNodes(SemanticsMatcher.expectValue(SettingsSearchHighlighted, true), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .size

    private fun show(prepare: suspend SpamRepository.() -> Unit = {}) {
        val isolated = IsolatedRepositoryFixture(context).also { fixture = it }
        runBlocking(Dispatchers.IO) { isolated.repository.prepare() }
        val adapter = SpamRepositoryAdapter(isolated.repository)
        val viewModel =
            MainViewModel(
                appContext = context,
                repo = isolated.repository,
                syncDatabase = SyncDatabaseUseCase(adapter),
                manageBlocklist = ManageBlocklistUseCase(adapter),
                exportLogs = ExportLogsUseCase(context),
            )
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.setContent { CallShieldTheme { SettingsScreen(viewModel) } }
    }

    private companion object {
        const val STEPS = 40
        const val STEP_MS = 100L
    }
}
