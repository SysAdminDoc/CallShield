package com.sysadmindoc.callshield.ui.screens.recent

import android.app.Application
import android.content.Context
import android.provider.CallLog
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import com.sysadmindoc.callshield.util.localizedDateTimeFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

/**
 * A row in Recent shows how long the call rang and how long it was connected,
 * apart, and why it ended unanswered. TalkBack hears the times in words and the
 * reason as part of the row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class RecentCallTimesScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `a missed call shows how long it rang and why nobody answered`() {
        show(
            RecentCall(
                number = A,
                type = CallLog.Calls.MISSED_TYPE,
                date = DATE,
                duration = 0,
                ringSeconds = 2,
                missedReason = CallLog.Calls.USER_MISSED_SHORT_RING or CallLog.Calls.USER_MISSED_LOW_RING_VOLUME,
            ),
        )
        val reason = "Caller hung up after a short ring · Ring volume was low"

        composeRule.onNodeWithText("Rang 2s").assertExists()
        composeRule.onNodeWithText(reason).assertExists()
        assertTrue(composeRule.onAllNodesWithText("Talked", substring = true).fetchSemanticsNodes().isEmpty())
        // The row TalkBack reads holds the reason and the spoken ring time.
        val row = composeRule.onNode(hasClickAction() and hasText(reason)).fetchSemanticsNode()
        assertTrue(
            row.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .contains("Rang for 2 seconds"),
        )
    }

    @Test
    fun `an answered call shows the ring and the talk time apart, at the second`() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
        show(RecentCall(number = A, type = CallLog.Calls.INCOMING_TYPE, date = DATE, duration = 125, ringSeconds = 4))

        composeRule.onNodeWithText("Rang 4s").assertExists()
        composeRule.onNodeWithText("Talked 2m 5s").assertExists()
        val time = localizedDateTimeFormat(context, withSeconds = true).format(Date(DATE))
        assertTrue(time, time.count { it == ':' } == 2)
        composeRule.onNodeWithText(time).assertExists()
        val row = composeRule.onNode(hasClickAction() and hasText("Talked 2m 5s")).fetchSemanticsNode()
        val spoken = row.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertTrue(spoken.toString(), "Rang for 4 seconds" in spoken && "Talked for 2 minutes and 5 seconds" in spoken)
    }

    @Test
    fun `an outgoing call nobody picked up says so`() {
        show(RecentCall(number = A, type = CallLog.Calls.OUTGOING_TYPE, date = DATE, duration = 0, ringSeconds = 25))

        composeRule.onNodeWithText("Rang 25s").assertExists()
        composeRule.onNodeWithText("Not answered").assertExists()
    }

    @Test
    fun `a call the app didn't see ring shows only its talk time`() {
        show(RecentCall(number = A, type = CallLog.Calls.INCOMING_TYPE, date = DATE, duration = 30, ringSeconds = null))

        composeRule.onNodeWithText("Talked 30s").assertExists()
        assertEquals(0, composeRule.onAllNodesWithText("Rang", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `a blocked call says what blocked it`() {
        show(
            RecentCall(
                number = A,
                type = CallLog.Calls.BLOCKED_TYPE,
                date = DATE,
                duration = 0,
                blockReason = CallLog.Calls.BLOCK_REASON_RESTRICTED_NUMBER,
            ),
        )

        composeRule.onNodeWithText("Blocked, private number").assertExists()
    }

    private fun show(call: RecentCall) {
        composeRule.setContent {
            CallShieldTheme {
                Column {
                    RecentCallItem(call = call, onOpenDetail = {}, onTemporaryAllow = {}, onTemporaryBlock = {})
                }
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val A = "+12125550111"
        const val DATE = 1_765_000_000_000L
    }
}
