package com.sysadmindoc.callshield.ui.screens.details

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import com.sysadmindoc.callshield.data.remote.ExternalLookup
import com.sysadmindoc.callshield.data.remote.parseSkipCallsBody
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The online lookup's note on a number's page read "SkipCalls: Flagged as
 * robocall" in every language, since the parser wrote it in English. It now
 * comes from the app's text, with the service's name kept as it is.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class WebLookupNoteTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val categories = listOf("scam", "robocall", "telemarketer", "fraud")

    @Test
    fun `in English the note reads as it always did`() {
        showNotes(categories)

        categories.forEach { category ->
            composeRule.onNodeWithText("SkipCalls: Flagged as $category").assertIsDisplayed()
        }
    }

    @Test
    @Config(qualifiers = "es")
    fun `in Spanish the note is Spanish and keeps the SkipCalls name`() {
        showNotes(categories)

        listOf(
            "SkipCalls: marcado como estafa",
            "SkipCalls: marcado como llamada automática",
            "SkipCalls: marcado como telemarketing",
            "SkipCalls: marcado como fraude",
        ).forEach { note -> composeRule.onNodeWithText(note).assertIsDisplayed() }
        composeRule.onAllNodesWithText("Flagged", substring = true).assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "es")
    fun `a lookup with no category adds no note`() {
        showNotes(listOf("unknown"))

        composeRule.onAllNodesWithText("SkipCalls", substring = true).assertCountEquals(0)
    }

    private fun showNotes(categories: List<String>) {
        val results =
            categories.map { category ->
                ExternalLookup.combine(listOf(parseSkipCallsBody("""{"is_spam":true,"status_description":"$category"}""")))
            }
        composeRule.setContent {
            CallShieldTheme {
                Column { results.forEach { result -> WebLookupNotes(result) } }
            }
        }
    }
}
