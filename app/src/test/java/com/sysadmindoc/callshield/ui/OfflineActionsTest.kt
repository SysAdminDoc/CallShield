package com.sysadmindoc.callshield.ui

import android.app.Application
import android.provider.CallLog
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.sysadmindoc.callshield.data.model.BlockedCall
import com.sysadmindoc.callshield.ui.screens.details.NumberReportActions
import com.sysadmindoc.callshield.ui.screens.main.BlockedCallItem
import com.sysadmindoc.callshield.ui.screens.main.DashboardHeroCard
import com.sysadmindoc.callshield.ui.screens.main.buildDashboardStatusModel
import com.sysadmindoc.callshield.ui.screens.recent.RecentCall
import com.sysadmindoc.callshield.ui.screens.recent.RecentCallItem
import com.sysadmindoc.callshield.ui.screens.settings.ExternalBlocklistSettings
import com.sysadmindoc.callshield.ui.screens.settings.FeedMirrorSettings
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * With strict offline mode on, the actions that can only work online are
 * hidden, and they come back when it's off (#62). What works on the phone
 * stays: Call, Allow, Block, Not spam, lists already added.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class OfflineActionsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val online = mutableStateOf(true)

    private fun count(text: String) = composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    /** Shows [content] online, then offline, and returns how many [text] nodes each had. */
    private fun countBothWays(
        text: String,
        expand: Boolean = false,
        content: @Composable (Boolean) -> Unit,
    ): Pair<Int, Int> {
        composeRule.setContent { CallShieldTheme { Column { content(online.value) } } }
        if (expand) composeRule.onNodeWithContentDescription("Expand details").performClick()
        val shown = count(text)
        online.value = false
        composeRule.waitForIdle()
        return shown to count(text)
    }

    @Test
    fun `the number screen hides both reports and keeps Call`() {
        val (shown, hidden) =
            countBothWays("Report publicly on GitHub") { isOnline ->
                NumberReportActions(note = null, onReport = {}, onCall = {}, onReportOnGitHub = {}, online = isOnline)
            }

        assertEquals(1 to 0, shown to hidden)
        assertEquals(0, count("Report"))
        composeRule.onNodeWithText("Call").assertExists()
    }

    @Test
    fun `a Recent calls row hides the web search and keeps Allow`() {
        val (shown, hidden) =
            countBothWays("Google", expand = true) { isOnline ->
                RecentCallItem(
                    call = RecentCall(NUMBER, CallLog.Calls.INCOMING_TYPE, 1_000L, 30),
                    onOpenDetail = {},
                    onTemporaryAllow = {},
                    onTemporaryBlock = {},
                    online = isOnline,
                )
            }

        assertEquals(1 to 0, shown to hidden)
        composeRule.onNodeWithText("Allow").assertExists()
    }

    @Test
    fun `a Blocked log row hides the web search`() {
        val (shown, hidden) =
            countBothWays("Google", expand = true) { isOnline ->
                BlockedCallItem(
                    call = BlockedCall(id = 1, number = NUMBER, timestamp = 1_000L, isCall = true, matchReason = "database"),
                    onTap = {},
                    onTemporaryAllow = {},
                    onTemporaryBlock = {},
                    onSelect = {},
                    online = isOnline,
                )
            }

        assertEquals(1 to 0, shown to hidden)
    }

    @Test
    fun `the bar under picked calls hides Report and keeps Block and Not spam`() {
        val (shown, hidden) =
            countBothWays("Report") { isOnline ->
                NumberSelectionBar(count = 2, onCancel = {}, onAction = {}, online = isOnline)
            }

        assertEquals(1 to 0, shown to hidden)
        composeRule.onNodeWithText("Block").assertExists()
        composeRule.onNodeWithText("Not spam").assertExists()
    }

    @Test
    fun `Home's sync button goes once the lists are on the phone`() {
        val status =
            buildDashboardStatusModel(
                blockCallsEnabled = true,
                blockSmsEnabled = true,
                callPermissionsReady = true,
                smsPermissionsReady = true,
                permissionsReady = true,
                spamDatabaseReady = true,
                callScreenerReady = true,
                overlayGranted = true,
                notificationsGranted = true,
            )
        val databaseCount = mutableStateOf(0)
        val (shown, hidden) =
            countBothWays("Sync database") { isOnline ->
                DashboardHeroCard(
                    dashboardStatus = status,
                    heroTitle = "Protection Active",
                    heroSubtitle = "Calls and texts are actively protected.",
                    requiredSetupComplete = 3,
                    requiredSetupTotal = 3,
                    engineCount = 8,
                    lastSync = 0L,
                    lastSyncSource = "",
                    syncState = SyncState.Idle,
                    heroAction = null,
                    strictOffline = !isOnline,
                    databaseCount = databaseCount.value,
                )
            }

        assertEquals("an empty database can still load the bundled list offline", 1 to 1, shown to hidden)
        databaseCount.value = 1_234
        composeRule.waitForIdle()
        assertEquals(0, count("Sync database"))
        online.value = true
        composeRule.waitForIdle()
        assertEquals(1, count("Sync database"))
    }

    @Test
    fun `the lists card hides the catalog and the link form and keeps the file import`() {
        val (shown, hidden) =
            countBothWays("Blocklist URL") { isOnline ->
                ExternalBlocklistSettings(
                    url = "",
                    label = "",
                    kind = "blocklist",
                    onKindChange = {},
                    onImportLabelFile = {},
                    subscriptions = emptyList(),
                    catalog = emptyList(),
                    onAddCatalogList = {},
                    preview = null,
                    result = null,
                    onUrlChange = {},
                    onLabelChange = {},
                    onPreview = {},
                    onApply = {},
                    onApplyPreview = {},
                    onToggle = { _, _ -> },
                    onRemove = {},
                    canUndo = false,
                    onUndo = {},
                    onClearResult = {},
                    online = isOnline,
                )
            }

        assertEquals(1 to 0, shown to hidden)
        composeRule.onNodeWithText("Offline mode is on, so lists cannot be downloaded right now.").assertExists()
        composeRule.onNodeWithText("Import from a file").assertExists()
    }

    @Test
    fun `the mirror card hides the address field and keeps Remove`() {
        val (shown, hidden) =
            countBothWays("Mirror address (https)") { isOnline ->
                FeedMirrorSettings(
                    input = "",
                    savedUrl = "https://mirror.example/callshield/",
                    result = null,
                    onInputChange = {},
                    onSave = {},
                    onRemove = {},
                    onClearResult = {},
                    online = isOnline,
                )
            }

        assertEquals(1 to 0, shown to hidden)
        composeRule.onNodeWithText("Remove").assertExists()
    }

    private companion object {
        const val NUMBER = "+12125550147"
    }
}
