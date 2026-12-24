package com.sysadmindoc.callshield.ui.screens.settings

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.sysadmindoc.callshield.data.model.ExternalBlocklistSubscription
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Voice Access and Switch Access work from the nodes a row has, not from
 * TalkBack's custom actions, so removing a list needs a button of its own
 * with the list's name on it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class ExternalBlocklistRowAccessTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val subscription =
        ExternalBlocklistSubscription(id = "daily", label = "Daily list", url = "https://lists.example.test/daily.txt", lastNumberCount = 3)

    @Test
    fun `the row toggles its list and the remove button carries the list's name`() {
        val toggled = mutableListOf<Boolean>()
        var removed = 0
        composeRule.setContent {
            CallShieldTheme { ExternalBlocklistSubscriptionRow(subscription, onToggle = { toggled += it }, onRemove = { removed++ }) }
        }

        composeRule.onAllNodes(hasClickAction()).assertCountEquals(2)
        composeRule
            .onNode(hasText("Daily list") and hasClickAction())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf(false), toggled)
        assertEquals("toggling doesn't remove", 0, removed)

        composeRule.onNodeWithContentDescription("Remove Daily list").assertHasClickAction().performClick()

        assertEquals(1, removed)
        assertEquals("removing doesn't toggle", listOf(false), toggled)
    }

    @Test
    fun `a list that counts reports offers a floor and says what it left out`() {
        val picked = mutableListOf<Int>()
        var shown by mutableStateOf(subscription.copy(countsReports = true, minReports = 2, lastBelowFloor = 40))
        var online by mutableStateOf(true)
        composeRule.setContent {
            CallShieldTheme { ExternalBlocklistSubscriptionRow(shown, onToggle = {}, onRemove = {}, online = online, onMinReports = { picked += it }) }
        }

        composeRule.onNodeWithText("Left out 40 numbers with fewer than 2 reports").assertExists()
        composeRule.onNodeWithContentDescription("2 reports or more").assertIsSelected().performClick()
        assertEquals("the floor it has already", emptyList<Int>(), picked)
        composeRule.onNodeWithContentDescription("3 reports or more").performClick()
        composeRule.onNodeWithContentDescription("1 report or more").performClick()
        assertEquals(listOf(3, 1), picked)

        // A new floor downloads the list again, and one that's off has nothing to count.
        online = false
        composeRule.onNodeWithContentDescription("3 reports or more").assertDoesNotExist()
        online = true
        shown = shown.copy(enabled = false)
        composeRule.onNodeWithContentDescription("3 reports or more").assertDoesNotExist()
        // A list that stopped counting can still have its floor taken off.
        shown = subscription.copy(minReports = 2)
        composeRule.onNodeWithContentDescription("1 report or more").assertExists()
        shown = subscription
        composeRule.onNodeWithContentDescription("1 report or more").assertDoesNotExist()
    }

    /** #62: turning one on downloads it at once, so offline a list can only be turned off. */
    @Test
    fun `offline a list that's off can't be turned on, and one that's on can be turned off`() {
        val toggled = mutableListOf<Boolean>()
        var shown by mutableStateOf(subscription.copy(enabled = false))
        composeRule.setContent {
            CallShieldTheme { ExternalBlocklistSubscriptionRow(shown, onToggle = { toggled += it }, onRemove = {}, online = false) }
        }

        composeRule.onNode(hasText("Daily list") and hasRole(Role.Switch)).assertIsNotEnabled().performClick()
        assertEquals(emptyList<Boolean>(), toggled)

        shown = subscription.copy(enabled = true)
        composeRule.waitForIdle()
        composeRule.onNode(hasText("Daily list") and hasRole(Role.Switch)).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf(false), toggled)
    }

    private fun hasRole(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)
}
