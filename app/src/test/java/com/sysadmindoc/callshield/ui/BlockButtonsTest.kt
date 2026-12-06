package com.sysadmindoc.callshield.ui

import android.app.Application
import android.provider.CallLog
import android.telecom.DisconnectCause
import android.telecom.TelecomManager
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.sysadmindoc.callshield.data.model.BlockedCall
import com.sysadmindoc.callshield.ui.screens.main.BlockedCallItem
import com.sysadmindoc.callshield.ui.screens.main.GroupedCallItem
import com.sysadmindoc.callshield.ui.screens.recent.RecentCall
import com.sysadmindoc.callshield.ui.screens.recent.RecentCallItem
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #55: Senior care can hide the quick Block actions, so the person the phone
 * is set up for can't block a caller by mistake. Show block buttons brings
 * them back for 30 seconds; Unblock and Not spam never hide.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class BlockButtonsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val blocked = BlockedCall(id = 1, number = NUMBER, timestamp = 1_000L, isCall = true, matchReason = "database")

    @Test
    fun `the post-call screen leaves out Mark spam and block until it's asked for`() {
        showPostCall(hideBlock = true)

        assertEquals(0, count(MARK_SPAM))
        composeRule.onNodeWithText("Call back").assertExists()
        composeRule.onNodeWithText(SHOW).performClick()

        composeRule.onNodeWithText(MARK_SPAM).assertExists()
        assertEquals(0, count(SHOW))
    }

    @Test
    fun `the post-call screen keeps Mark spam and block when nothing is hidden`() {
        showPostCall(hideBlock = false)

        composeRule.onNodeWithText(MARK_SPAM).assertExists()
        assertEquals(0, count(SHOW))
    }

    @Test
    fun `the post-call screen shows neither Mark spam nor Show block buttons until the setting is read`() {
        val hide = mutableStateOf<Boolean?>(null)
        showPostCall { hide.value }

        assertEquals(0, count(MARK_SPAM))
        assertEquals(0, count(SHOW))
        composeRule.onNodeWithText("Call back").assertExists()

        hide.value = false
        composeRule.waitForIdle()
        assertEquals(1, count(MARK_SPAM))
        assertEquals(0, count(SHOW))
    }

    @Test
    fun `someone who hides Block never sees it while the setting loads`() {
        val hide = mutableStateOf<Boolean?>(null)
        showPostCall { hide.value }
        assertEquals(0, count(MARK_SPAM))

        hide.value = true
        composeRule.waitForIdle()
        assertEquals(0, count(MARK_SPAM))
        assertEquals(1, count(SHOW))
    }

    @Test
    fun `a reveal lasts 30 seconds and survives a redraw`() {
        composeRule.mainClock.autoAdvance = false
        showPostCall(hideBlock = true)
        composeRule.mainClock.advanceTimeByFrame()

        composeRule.onNodeWithText(SHOW).performClick()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals(1, count(MARK_SPAM))

        composeRule.mainClock.advanceTimeBy(BLOCK_BUTTONS_REVEAL_MS - 1_000L)
        assertEquals(1, count(MARK_SPAM))

        composeRule.mainClock.advanceTimeBy(2_000L)
        assertEquals(0, count(MARK_SPAM))
        assertEquals(1, count(SHOW))
    }

    @Test
    fun `a Recent calls row hides Block but keeps Allow`() {
        composeRule.setContent {
            CallShieldTheme {
                val blockButtons = rememberBlockButtons(hidden = true)
                RecentCallItem(
                    call = RecentCall(NUMBER, CallLog.Calls.INCOMING_TYPE, 1_000L, 30),
                    onOpenDetail = {},
                    onTemporaryAllow = {},
                    onTemporaryBlock = {},
                    blockButtons = blockButtons,
                )
            }
        }
        composeRule.onNodeWithContentDescription(EXPAND).performClick()

        assertEquals(0, count(BLOCK))
        composeRule.onNodeWithText("Allow").assertExists()
        composeRule.onNodeWithText(SHOW).performClick()
        composeRule.onNodeWithText(BLOCK).assertExists()
    }

    @Test
    fun `a Blocked log row hides Block but keeps Allow`() {
        composeRule.setContent {
            CallShieldTheme {
                val blockButtons = rememberBlockButtons(hidden = true)
                BlockedCallItem(
                    call = blocked,
                    onTap = {},
                    onTemporaryAllow = {},
                    onTemporaryBlock = {},
                    onSelect = {},
                    blockButtons = blockButtons,
                )
            }
        }
        composeRule.onNodeWithContentDescription(EXPAND).performClick()

        assertEquals(0, count(BLOCK))
        composeRule.onNodeWithText("Allow").assertExists()
        composeRule.onNodeWithText(SHOW).performClick()
        composeRule.onNodeWithText(BLOCK).assertExists()
    }

    @Test
    fun `a grouped Blocked log row swaps its Block icon for Show block buttons`() {
        val tapped = mutableListOf<String>()
        composeRule.setContent {
            CallShieldTheme {
                val blockButtons = rememberBlockButtons(hidden = true)
                GroupedCallItem(call = blocked, count = 3, onTap = {}, onBlock = { tapped += "block" }, blockButtons = blockButtons)
            }
        }

        assertEquals(0, composeRule.onAllNodes(hasContentDescription(BLOCK_NUMBER)).fetchSemanticsNodes().size)
        composeRule.onNodeWithContentDescription(SHOW).performClick()
        composeRule.onNodeWithContentDescription(BLOCK_NUMBER).performClick()
        composeRule.runOnIdle { assertEquals(listOf("block"), tapped) }
    }

    @Test
    fun `the bar under picked calls hides Block but keeps Report and Not spam`() {
        val picked = mutableListOf<SelectionAction>()
        composeRule.setContent {
            CallShieldTheme {
                val blockButtons = rememberBlockButtons(hidden = true)
                NumberSelectionBar(count = 2, onCancel = {}, onAction = { picked += it }, blockButtons = blockButtons)
            }
        }

        assertEquals(0, count(BLOCK))
        composeRule.onNodeWithText("Report").assertExists()
        composeRule.onNodeWithText("Not spam").assertExists()
        composeRule.onNodeWithText(SHOW).performClick()
        composeRule.onNodeWithText(BLOCK).performClick()
        composeRule.runOnIdle { assertEquals(listOf(SelectionAction.BLOCK), picked) }
    }

    private fun showPostCall(hideBlock: Boolean) {
        showPostCall { hideBlock }
    }

    private fun showPostCall(hideBlock: () -> Boolean?) {
        composeRule.setContent {
            CallShieldTheme {
                PostCallScreen(
                    details = PostCallDetails(NUMBER, TelecomManager.DURATION_SHORT, DisconnectCause.REMOTE),
                    onMarkSpam = {},
                    onCallBack = {},
                    onAddContact = {},
                    onDismiss = {},
                    hideBlock = hideBlock(),
                )
            }
        }
    }

    private fun count(text: String): Int = composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    private companion object {
        const val NUMBER = "+12125550123"
        const val SHOW = "Show block buttons"
        const val BLOCK = "Block"
        const val BLOCK_NUMBER = "Block number"
        const val MARK_SPAM = "Mark spam & block"
        const val EXPAND = "Expand details"
    }
}
