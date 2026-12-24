package com.sysadmindoc.callshield.ui.screens.more

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The release notes in What's new are the published changelog and stay in
 * English. In any other app language a line above them says so; in English
 * the page shows nothing extra.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ChangelogLanguageNoteTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(qualifiers = "es")
    fun `in Spanish a line says the notes are in English`() {
        composeRule.setContent { CallShieldTheme { ChangelogScreen() } }

        composeRule.onNodeWithText("Estas notas de la versión solo están en inglés.").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun `in English there is no such line`() {
        composeRule.setContent { CallShieldTheme { ChangelogScreen() } }

        composeRule.onNodeWithText("What changed in each version, newest first.").assertIsDisplayed()
        composeRule.onAllNodesWithText("only in English", substring = true).assertCountEquals(0)
    }
}
