package com.sysadmindoc.callshield.ui.screens.main

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import com.sysadmindoc.callshield.data.EmergencyAlertLog
import com.sysadmindoc.callshield.data.EmergencyAlertLog.Alert
import com.sysadmindoc.callshield.data.EmergencyAlertLog.Level
import com.sysadmindoc.callshield.data.EmergencyAlertLog.Moment
import com.sysadmindoc.callshield.data.EmergencyAlertText.Danger
import com.sysadmindoc.callshield.data.EmergencyAlertText.Places
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Home's card for the emergency texts (#81). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class EmergencyAlertCardTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `it shows the danger, the other one that's on and the text itself`() {
        val now = System.currentTimeMillis()
        val alert = Alert(Danger.MISSILE, Places(), "", "RSCHS", "РАКЕТНАЯ ОПАСНОСТЬ в Курской области", now, Moment(now, 0, 0))

        show(EmergencyAlertLog.View(Level.TAKE_COVER, alert, listOf(Danger.DRONE)), seesTexts = true)

        composeRule.onNodeWithText("Missile danger", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Go indoors", substring = true, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Also: Drone danger", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("RSCHS: РАКЕТНАЯ ОПАСНОСТЬ в Курской области", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `without the SMS permission it never says there are no alerts`() {
        show(EmergencyAlertLog.View(Level.NONE), seesTexts = false)

        composeRule.onNodeWithText("Can't see alert texts", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onAllNodesWithText("No alert texts", useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("None came", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }

    private fun show(
        view: EmergencyAlertLog.View,
        seesTexts: Boolean,
    ) = composeRule.setContent { CallShieldTheme { EmergencyAlertCard(view, seesTexts) } }
}
