package com.sysadmindoc.callshield.ui

import android.app.Application
import android.content.Intent
import android.telecom.DisconnectCause
import android.telecom.TelecomManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #43 asked for a way to call a number back once the call ends or drops. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class PostCallScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val tapped = mutableListOf<String>()
    private val actions = listOf("Mark spam & block", "Call back", "Add to contacts", "Not now")

    private fun showScreen(fontScale: Float? = null) {
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale ?: density.fontScale)) {
                CallShieldTheme {
                    PostCallScreen(
                        details = PostCallDetails("+12125550123", TelecomManager.DURATION_SHORT, DisconnectCause.REMOTE),
                        onMarkSpam = { tapped += "spam" },
                        onCallBack = { tapped += "call back" },
                        onAddContact = { tapped += "contact" },
                        onDismiss = { tapped += "dismiss" },
                    )
                }
            }
        }
    }

    @Test
    fun `call back is offered on the post-call screen and only fires its own action`() {
        showScreen()

        composeRule.onNodeWithText("Call back").performClick()

        composeRule.runOnIdle { assertEquals(listOf("call back"), tapped) }
    }

    @Test
    fun `call back opens the dialer with the caller's number instead of placing the call`() {
        val intent = PostCallIntents.callBack("+12125550123")

        assertEquals(Intent.ACTION_DIAL, intent.action)
        assertEquals("tel", intent.data?.scheme)
        assertEquals("+12125550123", intent.data?.schemeSpecificPart)
    }

    /** #50: every action belongs at the bottom, where a thumb reaches, with "Not now" among them. */
    @Test
    @Config(qualifiers = "+w411dp-h891dp")
    fun `every action sits together at the bottom of a tall phone`() {
        showScreen()

        val bounds = actions.map { composeRule.onNodeWithText(it).getBoundsInRoot() }
        bounds.zipWithNext().forEachIndexed { index, (above, below) ->
            val gap = below.top - above.bottom
            assertTrue("${actions[index]} to ${actions[index + 1]}: $gap apart", gap >= 0.dp && gap <= 16.dp)
        }
        val details = composeRule.onNodeWithText("3 seconds to 1 minute").getBoundsInRoot()
        val firstAction = bounds.first().top
        assertTrue("The actions start ${firstAction - details.bottom} below the call details", firstAction - details.bottom >= 200.dp)

        composeRule.onNodeWithText("Not now").performClick()
        composeRule.runOnIdle { assertEquals(listOf("dismiss"), tapped) }
    }

    @Test
    @Config(qualifiers = "+w320dp-h480dp")
    fun `a short screen with large text still shows every action`() {
        showScreen(fontScale = 1.6f)

        actions.forEach { composeRule.onNodeWithText(it).assertIsDisplayed() }
    }
}
