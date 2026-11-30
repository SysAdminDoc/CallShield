package com.sysadmindoc.callshield.ui.screens.main

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A trusted caller shows under its private name, and the pencil renames it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class TrustedNameControlTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `a named entry shows its name over the number, and the pencil opens the editor`() {
        var edits = 0
        val entry = WhitelistEntry(id = 1, number = NUMBER, name = "Mom's caregiver")
        composeRule.setContent {
            CallShieldTheme { WhitelistItem(entry, onRemove = {}, onToggleEmergency = {}, onEdit = { edits++ }) }
        }

        composeRule.onNodeWithText("Mom's caregiver").assertIsDisplayed()
        composeRule.onNodeWithText(PhoneFormatter.formatIsolated(NUMBER)).assertIsDisplayed()
        composeRule.onNodeWithTag(TRUSTED_EDIT_NAME_TAG).performClick()

        assertEquals(1, edits)
    }

    @Test
    fun `saving the editor hands back the new name and note`() {
        val saved = mutableListOf<Pair<String, String>>()
        val entry = WhitelistEntry(id = 1, number = NUMBER, name = "Mom's caregiver", description = "mornings")
        composeRule.setContent {
            CallShieldTheme { EditTrustedNameDialog(entry, onDismiss = {}, onSave = { name, note -> saved += name to note }) }
        }

        composeRule.onNodeWithText("Name this caller").assertIsDisplayed()
        composeRule.onNodeWithTag(TRUSTED_NAME_FIELD_TAG).performTextReplacement("  Rosa ")
        composeRule.onNodeWithText("Save").performClick()

        assertEquals(listOf("Rosa" to "mornings"), saved)
    }

    private companion object {
        const val NUMBER = "+15552345678"
    }
}
