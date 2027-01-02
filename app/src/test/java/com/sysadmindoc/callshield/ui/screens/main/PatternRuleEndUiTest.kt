package com.sysadmindoc.callshield.ui.screens.main

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import com.sysadmindoc.callshield.data.model.HashWildcardRule
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h1600dp")
class PatternRuleEndUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `an ended rule says so, shows as off, and asks how long when it's turned back on`() {
        val renewed = mutableListOf<Long?>()
        val rule = HashWildcardRule(pattern = "+1646555####", expiresAt = System.currentTimeMillis() - DAY)
        composeRule.setContent {
            CallShieldTheme { HashWildcardRuleItem(rule, onToggle = { error("toggled") }, onRenew = { renewed += it }, onDelete = {}) }
        }

        composeRule.onNodeWithText("Ended", substring = true).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("+1646555####").assertIsOff().performClick()
        composeRule.onNodeWithText("7 days").performClick()

        composeRule.runOnIdle { assertEquals(listOf<Long?>(7 * DAY), renewed) }
    }

    /** At the usual test size: on a larger one Robolectric never lets a dialog with a text field come to rest. */
    @Test
    @Config(qualifiers = "en-rUS")
    fun `the wildcard dialog hands over how long the rule lasts`() {
        val lasts = mutableListOf<Long?>()
        composeRule.setContent {
            CallShieldTheme { AddWildcardDialog(onDismiss = {}) { _, _, _, _, millis -> lasts += millis } }
        }

        composeRule.onNodeWithText("Pattern").performTextInput("+1900*")
        composeRule.onNodeWithText("30 days").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Add").performClick()

        composeRule.runOnIdle { assertEquals(listOf<Long?>(30 * DAY), lasts) }
    }

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
    }
}
