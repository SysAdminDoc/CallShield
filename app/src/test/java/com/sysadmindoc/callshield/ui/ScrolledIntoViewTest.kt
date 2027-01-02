@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A result below the edge of the screen comes into view when it arrives, and never when a page that still has it is opened again. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ScrolledIntoViewTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var result by mutableStateOf<StatusMessage?>(null)
    private var running by mutableStateOf(false)

    @Test
    fun `a new result scrolls into view, the one the page opened with doesn't`() {
        result = StatusMessage("Old list removed", success = true)
        composeRule.setContent {
            val arrived = arrivedHere(result)
            Page { result?.let { Text(it.text, Modifier.scrolledIntoView(arrived)) } }
        }
        composeRule.onNodeWithText("Old list removed").assertIsNotDisplayed()

        result = StatusMessage("New list removed", success = true)

        composeRule.onNodeWithText("New list removed").assertIsDisplayed()
    }

    @Test
    fun `a scan that ends with the same result as the last one still scrolls to it`() {
        composeRule.setContent {
            val ended = endedHere(running)
            Page { Text("Nothing found", Modifier.scrolledIntoView(ended)) }
        }
        composeRule.onNodeWithText("Nothing found").assertIsNotDisplayed()

        running = true
        composeRule.waitForIdle()
        running = false

        composeRule.onNodeWithText("Nothing found").assertIsDisplayed()
    }

    @Composable
    private fun Page(content: @Composable () -> Unit) {
        Column(Modifier.height(300.dp).verticalScroll(rememberScrollState())) {
            Spacer(Modifier.height(2_000.dp))
            content()
        }
    }
}
