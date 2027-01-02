package com.sysadmindoc.callshield.ui.screens.main

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.model.WildcardRule
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.util.regex.PatternSyntaxException

/**
 * Screening skips regex shapes that can backtrack badly, so a rule saved with
 * one showed as active and never matched. The dialog now refuses it up front.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class WildcardRegexDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `a regex screening would skip is refused, and the simple form of it is added`() {
        val nested = """^\+1(\d{3}){3}$"""
        val simple = """^\+1\d{9}$"""
        // The premise: screening never matches the nested form.
        assertFalse(WildcardRule(pattern = nested, isRegex = true).matches("+12125550101"))
        val added = mutableListOf<String>()
        composeRule.setContent {
            CallShieldTheme { AddWildcardDialog(onDismiss = {}) { pattern, _, _, _, _ -> added += pattern } }
        }

        composeRule.onNodeWithTag(BLOCKLIST_REGEX_CHECKBOX_TAG).performClick()
        composeRule.onNodeWithText("Regex").performTextInput(nested)
        composeRule.onNodeWithText("Add").performClick()

        composeRule.onNodeWithText("too complex", substring = true).assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(emptyList<String>(), added) }

        composeRule.onNodeWithText("Regex").performTextClearance()
        composeRule.onNodeWithText("Regex").performTextInput(simple)
        composeRule.onNodeWithText("Add").performClick()

        composeRule.runOnIdle { assertEquals(listOf(simple), added) }
    }

    @Test
    @Config(qualifiers = "es")
    fun `a broken regex is explained in the app's language and the parser's text goes to the log`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Java's English, which the dialog used to quote: "Unclosed character class near index 0".
        val parserText =
            runCatching { Regex("[") }
                .exceptionOrNull()
                ?.message
                .orEmpty()
                .lineSequence()
                .first()
        ShadowLog.reset()
        composeRule.setContent {
            CallShieldTheme { AddWildcardDialog(onDismiss = {}) { _, _, _, _, _ -> } }
        }

        composeRule.onNodeWithTag(BLOCKLIST_REGEX_CHECKBOX_TAG).performClick()
        composeRule.onNodeWithText(context.getString(R.string.dialog_regex_label)).performTextInput("[")
        composeRule.onNodeWithText(context.getString(R.string.dialog_add)).performClick()

        composeRule
            .onNodeWithText("No se puede leer este regex. Revisa los paréntesis, corchetes y símbolos e inténtalo de nuevo.")
            .assertIsDisplayed()
        composeRule.onAllNodesWithText(parserText, substring = true).assertCountEquals(0)
        assertTrue(
            "the parser's own text is kept in the log",
            ShadowLog.getLogs().any { log -> log.throwable is PatternSyntaxException },
        )
    }

    @Test
    fun `the regex row keeps a 48dp touch target`() {
        // The checkbox inside takes no clicks of its own, so it no longer pads itself to 48dp.
        composeRule.setContent {
            CallShieldTheme { AddWildcardDialog(onDismiss = {}) { _, _, _, _, _ -> } }
        }

        val row = composeRule.onNodeWithTag(BLOCKLIST_REGEX_CHECKBOX_TAG).fetchSemanticsNode()
        val minimumPixels = with(composeRule.density) { 48.dp.toPx() }
        assertTrue("Row was ${row.boundsInRoot.height}px", row.boundsInRoot.height >= minimumPixels)
    }
}
