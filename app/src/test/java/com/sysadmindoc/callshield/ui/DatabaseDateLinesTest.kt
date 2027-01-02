package com.sysadmindoc.callshield.ui

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.ui.screens.main.DashboardHeroCard
import com.sysadmindoc.callshield.ui.screens.main.buildDashboardStatusModel
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

/** The day the spam data is from shows apart from the last check, and old data is said in words. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class DatabaseDateLinesTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `a fresh list shows its day alone, an old one says so, and no date shows nothing`() {
        composeRule.setContent {
            CallShieldTheme {
                Column {
                    DatabaseDateLines("2026-12-18", noon("2027-01-01"))
                    DatabaseDateLines("2026-12-10", noon("2026-12-25"))
                    DatabaseDateLines("2025-12-01", noon("2026-12-25"))
                    DatabaseDateLines("", noon("2026-12-25"))
                }
            }
        }

        assertEquals(1, count("Data from Dec 18"))
        assertEquals(1, count("Data from Dec 10"))
        assertEquals(1, count("Data from Dec 1, 2025"))
        assertEquals("only the two older than 14 days", 2, count(context.getString(R.string.dashboard_data_old)))
    }

    @Test
    fun `Home says it just checked while the list itself is old`() {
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
        composeRule.setContent {
            CallShieldTheme {
                DashboardHeroCard(
                    dashboardStatus = status,
                    heroTitle = "Protection Active",
                    heroSubtitle = "Calls and texts are actively protected.",
                    requiredSetupComplete = 3,
                    requiredSetupTotal = 3,
                    engineCount = 8,
                    lastSync = System.currentTimeMillis(),
                    lastSyncSource = "",
                    databaseUpdated = LocalDate.now().minusDays(20).toString(),
                    syncState = SyncState.Idle,
                    heroAction = null,
                    databaseCount = 1_234,
                )
            }
        }

        assertEquals(1, count("Checked just now"))
        assertEquals(1, count(context.getString(R.string.dashboard_data_old)))
    }

    private fun noon(day: String): Long =
        LocalDate
            .parse(day)
            .atTime(12, 0)
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

    private fun count(text: String): Int = composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().size
}
