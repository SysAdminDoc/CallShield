package com.sysadmindoc.callshield.ui.screens.settings

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.SeniorCareSettings
import com.sysadmindoc.callshield.data.SoundTuning
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * TalkBack reads a button's content description in place of its text, so the
 * Hear it button's description has to change with it: what it plays, then
 * Stop while it plays.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class SpeechHearButtonTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `TalkBack hears what the button plays, then Stop while it plays`() {
        val preview = SpeechPreviewState(context) {}
        val what = context.getString(R.string.settings_senior_hear_caller)
        composeRule.setContent {
            SpeechHearButton(preview, SeniorCareSettings(), R.string.settings_senior_hear_caller) { _, name -> name }
        }
        composeRule.onNodeWithContentDescription(what).assertHasClickAction()

        composeRule.runOnIdle { preview.say(what, "Rosa", SoundTuning(), engine = "") }

        composeRule.onNodeWithContentDescription("Stop").assertHasClickAction()
        composeRule.onNodeWithContentDescription(what).assertDoesNotExist()
        composeRule.runOnIdle { preview.stop() }
    }
}
