package com.sysadmindoc.callshield.ui.screens.settings

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.sysadmindoc.callshield.data.ExternalBlocklistParser
import com.sysadmindoc.callshield.data.model.ExternalBlocklistSubscription
import com.sysadmindoc.callshield.data.model.ListCatalogEntry
import com.sysadmindoc.callshield.data.model.ListNumberPlan
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** A recommended list shows where it's from and its license before it can be added. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class ListCatalogSectionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val entry =
        ListCatalogEntry(
            id = "opencallshield-co",
            name = "OpenCallShield",
            url = "https://raw.githubusercontent.com/jhonsu01/OpenCallShield/main/spam_numbers.json",
            homepage = "https://github.com/jhonsu01/OpenCallShield",
            license = "MIT",
            licenseUrl = "https://github.com/jhonsu01/OpenCallShield/blob/main/LICENSE",
            format = "json",
            numberPlan = ListNumberPlan("CO", "57", "0", listOf(10)),
        )

    @Test
    fun `a list shows its country and license beside Add, and Add adds that list`() {
        val added = mutableListOf<ListCatalogEntry>()
        composeRule.setContent {
            CallShieldTheme { Column { ListCatalogSection(listOf(entry), emptyList()) { added += it } } }
        }

        composeRule.onNodeWithText("Colombia").assertIsDisplayed()
        composeRule.onNodeWithText("MIT license").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Add OpenCallShield").performClick()

        assertEquals(listOf(entry), added)
    }

    @Test
    fun `a list says how it's checked, and Add uses the floor that's picked`() {
        val checked = entry.copy(minReports = 2, review = "accepts single reports, not reviewed")
        val added = mutableListOf<ListCatalogEntry>()
        composeRule.setContent {
            CallShieldTheme { Column { ListCatalogSection(listOf(checked), emptyList()) { added += it } } }
        }

        composeRule.onNodeWithText("How it's checked: accepts single reports, not reviewed").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("2 reports or more").assertIsSelected()
        composeRule.onNodeWithContentDescription("Add OpenCallShield").performClick()
        composeRule.onNodeWithContentDescription("5 reports or more").performClick()
        composeRule.onNodeWithContentDescription("5 reports or more").assertIsSelected()
        composeRule.onNodeWithContentDescription("Add OpenCallShield").performClick()

        assertEquals(listOf(checked, checked.copy(minReports = 5)), added)
    }

    @Test
    fun `a list that stopped updating says since when, before and after it's added`() {
        val stopped = entry.copy(lastUpdated = LocalDate.of(2026, 8, 11))
        val added = ExternalBlocklistSubscription(id = "x", url = stopped.url, label = stopped.name, catalogId = stopped.id)
        composeRule.setContent {
            CallShieldTheme {
                Column {
                    ListCatalogSection(listOf(stopped), emptyList()) {}
                    ListCatalogSection(listOf(stopped), listOf(added)) {}
                }
            }
        }

        composeRule.onAllNodesWithText("Not updated since Aug 11, 2026").assertCountEquals(2)
    }

    @Test
    fun `a list without a note or a floor shows neither`() {
        composeRule.setContent {
            CallShieldTheme { Column { ListCatalogSection(listOf(entry), emptyList()) {} } }
        }

        composeRule.onNodeWithText("How it's checked", substring = true).assertDoesNotExist()
        composeRule.onNodeWithContentDescription("2 reports or more").assertDoesNotExist()
    }

    @Test
    fun `a list already subscribed shows Added instead of Add`() {
        val subscribed =
            ExternalBlocklistSubscription(
                id = ExternalBlocklistParser.idForUrl(entry.url),
                label = "My Colombian list",
                url = entry.url,
            )
        composeRule.setContent {
            CallShieldTheme { Column { ListCatalogSection(listOf(entry), listOf(subscribed)) {} } }
        }

        composeRule.onNodeWithText("Added").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Add OpenCallShield").assertDoesNotExist()
    }
}
