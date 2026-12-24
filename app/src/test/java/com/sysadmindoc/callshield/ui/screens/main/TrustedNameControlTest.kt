package com.sysadmindoc.callshield.ui.screens.main

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import androidx.activity.result.ActivityResult
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.TrustedReminder
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import com.sysadmindoc.callshield.ui.UndoableRemoval
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A trusted caller shows under its private name, and the pencil renames it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class TrustedNameControlTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()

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
        val saved = mutableListOf<Triple<String, String, String>>()
        val entry = WhitelistEntry(id = 1, number = NUMBER, name = "Mom's caregiver", description = "mornings", reminder = "Dog's name?")
        composeRule.setContent {
            CallShieldTheme { EditTrustedNameDialog(entry, onDismiss = {}, onSave = { name, note, reminder -> saved += Triple(name, note, reminder) }) }
        }

        composeRule.onNodeWithText("Name this caller").assertIsDisplayed()
        composeRule.onNodeWithTag(TRUSTED_NAME_FIELD_TAG).performTextReplacement("  Rosa ")
        composeRule.onNodeWithText("Save").performClick()

        assertEquals(listOf(Triple("Rosa", "mornings", "Dog's name?")), saved)
    }

    /** #53: the question to ask is one line, capped where the repository caps it, and saved clean. */
    @Test
    fun `the question to ask is capped at 80 characters and saved trimmed`() {
        var saved: String? = null
        val entry = WhitelistEntry(id = 1, number = NUMBER)
        composeRule.setContent {
            CallShieldTheme { EditTrustedNameDialog(entry, onDismiss = {}, recorderAvailable = false, onSave = { _, _, reminder -> saved = reminder }) }
        }

        composeRule.onNodeWithTag(TRUSTED_REMINDER_FIELD_TAG).performTextReplacement("  " + "a".repeat(100))
        composeRule.onNodeWithText("Save").performClick()

        assertEquals("a".repeat(TrustedReminder.MAX_LENGTH - 2), saved)
    }

    /** #60: many phones have no recorder app; then Record stays hidden and picking a file is the way in. */
    @Test
    fun `with no recorder app Record is hidden, picking a file stays, and a hint says how to record`() {
        assertFalse(hasSoundRecorder(app))
        val entry = WhitelistEntry(id = 1, number = NUMBER)
        composeRule.setContent {
            CallShieldTheme { EditTrustedNameDialog(entry, onDismiss = {}, onSave = { _, _, _ -> }) }
        }

        composeRule.onNodeWithTag(TRUSTED_RECORD_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(TRUSTED_PICK_SOUND_TAG).assertExists()
        composeRule.onNodeWithTag(TRUSTED_RECORD_HINT_TAG).assertExists()
        composeRule.onNodeWithText("The photo and ring sound stay on this phone. They aren't in backups.").assertExists()
    }

    @Test
    fun `a recorder app that answers the record request gets a Record button`() {
        val resolve =
            ResolveInfo().apply {
                activityInfo =
                    ActivityInfo().apply {
                        packageName = "com.example.recorder"
                        name = "com.example.recorder.Record"
                    }
            }
        shadowOf(app.packageManager).addResolveInfoForIntent(recordSoundIntent(), resolve)
        assertTrue(hasSoundRecorder(app))
        val entry = WhitelistEntry(id = 1, number = NUMBER)
        composeRule.setContent {
            CallShieldTheme { EditTrustedNameDialog(entry, onDismiss = {}, onSave = { _, _, _ -> }) }
        }

        composeRule.onNodeWithTag(TRUSTED_RECORD_TAG).assertExists()
        composeRule.onNodeWithTag(TRUSTED_RECORD_HINT_TAG).assertDoesNotExist()
    }

    /** #60: what the recorder hands back is imported; a cancel or an empty answer changes nothing. */
    @Test
    fun `only a recording the recorder actually returned is imported`() {
        val recording = Uri.parse("content://com.example.recorder/recordings/7")

        assertEquals(recording, recordedSound(ActivityResult(Activity.RESULT_OK, Intent().setData(recording))))
        assertNull(recordedSound(ActivityResult(Activity.RESULT_OK, null)))
        assertNull(recordedSound(ActivityResult(Activity.RESULT_OK, Intent())))
        assertNull(recordedSound(ActivityResult(Activity.RESULT_CANCELED, Intent().setData(recording))))
    }

    @Test
    fun `a removed photo offers Undo in the editor, and the tap on it settles nothing`() {
        val steps = mutableListOf<String>()
        showMedia(steps)

        composeRule.onNodeWithText(REMOVE_PHOTO).performScrollTo().performClick()

        composeRule.onNodeWithText("Photo removed").assertIsDisplayed()
        assertEquals(listOf("removed"), steps)
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(UNDO_OVER_MS)
        assertEquals(listOf("removed", "undone"), steps)
    }

    @Test
    fun `a removed ring sound is let go once its Undo has passed, and not before`() {
        val steps = mutableListOf<String>()
        showMedia(steps)

        composeRule.onNodeWithText(REMOVE_RING).performScrollTo().performClick()

        composeRule.onNodeWithText("Ring sound removed").assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(UNDO_STILL_UP_MS)
        assertEquals(listOf("removed"), steps)
        composeRule.mainClock.advanceTimeBy(UNDO_OVER_MS)
        composeRule.waitForIdle()
        assertEquals(listOf("removed", "settled"), steps)
        composeRule.onNodeWithText("Undo").assertDoesNotExist()
    }

    @Test
    fun `closing the editor ends the Undo and lets the file go`() {
        val steps = mutableListOf<String>()
        val open = showMedia(steps)
        composeRule.onNodeWithText(REMOVE_PHOTO).performScrollTo().performClick()
        composeRule.onNodeWithText("Undo").assertIsDisplayed()

        open.value = false
        composeRule.waitForIdle()

        assertEquals(listOf("removed", "settled"), steps)
    }

    /** The editor on an entry with a photo and a ring sound; [steps] gets what its Remove buttons and their Undo do. */
    private fun showMedia(steps: MutableList<String>): MutableState<Boolean> {
        val removal = { onRemoved: (UndoableRemoval) -> Unit ->
            steps += "removed"
            onRemoved(UndoableRemoval(undo = { steps += "undone" }, settle = { steps += "settled" }))
        }
        val media = TrustedMediaActions(removePhoto = { _, onRemoved -> removal(onRemoved) }, removeRing = { _, onRemoved -> removal(onRemoved) })
        val entry = WhitelistEntry(id = 1, number = NUMBER, photoFile = "photo-gone.jpg", ringFile = "ring-gone.mp3")
        val open = mutableStateOf(true)
        composeRule.setContent {
            CallShieldTheme { if (open.value) EditTrustedNameDialog(entry, onDismiss = {}, media = media, onSave = { _, _, _ -> }) }
        }
        return open
    }

    @Test
    fun `a trusted entry with a question shows it on its row`() {
        val entry = WhitelistEntry(id = 1, number = NUMBER, name = "Rosa", reminder = "Dog's name?")
        composeRule.setContent {
            CallShieldTheme { WhitelistItem(entry, onRemove = {}, onToggleEmergency = {}) }
        }

        composeRule.onNodeWithText("Question to ask: Dog's name?").assertIsDisplayed()
    }

    private companion object {
        const val NUMBER = "+15552345678"

        // The label comes after the button's icon, with a space between.
        const val REMOVE_PHOTO = " Remove photo"
        const val REMOVE_RING = " Remove"

        // A snackbar with an action stays 10 seconds.
        const val UNDO_STILL_UP_MS = 8_000L
        const val UNDO_OVER_MS = 15_000L
    }
}
