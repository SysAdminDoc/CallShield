package com.sysadmindoc.callshield.ui.screens.details

import android.app.Application
import android.content.Intent
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Brazil's official lookup page shows for +55 numbers only, and its address never holds the number. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class CompanyLookupLinkTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `a Brazilian number opens the page without the number`() {
        composeRule.setContent { CallShieldTheme { CompanyLookupLink("+551130034070") } }

        composeRule.onNodeWithText("See which company this is").performClick()

        val opened = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, opened.action)
        assertEquals(BRAZIL_COMPANY_LOOKUP_URL, opened.dataString)
    }

    @Test
    fun `other countries don't show it`() {
        composeRule.setContent {
            CallShieldTheme {
                CompanyLookupLink("+12125550101")
                CompanyLookupLink("+351211234567")
            }
        }

        assertEquals(0, composeRule.onAllNodes(hasText("See which company this is")).fetchSemanticsNodes().size)
    }
}
