package com.sysadmindoc.callshield.service

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #53, #60: what the incoming popup shows for a trusted caller's question and photo. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class CallerOverlayReminderTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun `a question shows as its own line, and nothing shows without one`() {
        val asked = CallerOverlayIdentity(name = "Rosa", reminder = " What's the dog's name? ")

        assertEquals("Not sure it's really them? Ask: What's the dog's name?", overlayReminderLine(context, asked, outgoingRiskWarning = false))
        assertEquals(context.getString(R.string.overlay_trusted_reminder, "What's the dog's name?"), overlayReminderLine(context, asked, false))
        assertNull(overlayReminderLine(context, CallerOverlayIdentity(name = "Rosa"), false))
        assertNull(overlayReminderLine(context, CallerOverlayIdentity(reminder = "   "), false))
    }

    @Test
    fun `an outgoing-call warning shows neither the question nor the photo`() {
        val identity = CallerOverlayIdentity(reminder = "Dog's name?", photo = PHOTO)

        assertNull(overlayReminderLine(context, identity, outgoingRiskWarning = true))
        assertFalse(overlayShowsPhoto(identity, outgoingRiskWarning = true))
        assertTrue(overlayShowsPhoto(identity, outgoingRiskWarning = false))
        assertFalse(overlayShowsPhoto(CallerOverlayIdentity(name = "Rosa"), outgoingRiskWarning = false))
    }

    /** A saved contact rings with no popup; a question or photo alone still gets one. */
    @Test
    fun `a question or a photo is reason enough for the popup`() {
        assertTrue(CallerOverlayIdentity(reminder = "Dog's name?").isNotEmpty())
        assertTrue(CallerOverlayIdentity(photo = PHOTO).isNotEmpty())
        assertFalse(CallerOverlayIdentity().isNotEmpty())
    }

    /** A sealed question this phone can't open, with nothing else to show, gets no blank popup. */
    @Test
    fun `a question that won't open, with nothing else to show, drops the popup`() {
        val sealed = "enc1:not-ours"
        val nothing = { 0 }

        assertTrue(overlayLostItsOnlyReason(sealed, CallerOverlayIdentity(), 0, "", false, nothing))
        assertFalse("its photo still shows", overlayLostItsOnlyReason(sealed, CallerOverlayIdentity(photo = PHOTO), 0, "", false, nothing))
        assertFalse("a flagged call keeps its popup", overlayLostItsOnlyReason(sealed, CallerOverlayIdentity(), 60, "", false, nothing))
    }

    private companion object {
        const val PHOTO = "photo-0b4d2c55-7f3e-4b7a-9a59-1c2d3e4f5a6b.jpg"
    }
}
