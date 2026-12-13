package com.sysadmindoc.callshield.service.senior

import android.app.Application
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTextToSpeech

/**
 * The spoken caller plays on the ring stream, the same as the ringtone it
 * talks over, so a volume can't lift one above the other. The speech gets its
 * own audio session with a loudness boost instead.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class TtsSpeakerTest {
    private val application: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun `speech plays on its own session with a loudness boost over the ringtone`() {
        // #67: "The spoken TTS caller name is drowned out by the ringtone music."
        val speaker = TtsSpeaker(application)
        engineReady()

        speaker.speak("Call from Daughter") {}
        idle()

        assertEquals("Call from Daughter", shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).lastSpokenText)
        val session = checkNotNull(ShadowTextToSpeech.getLastParams()).getInt(TextToSpeech.Engine.KEY_PARAM_SESSION_ID)
        assertTrue("speech has its own audio session", session > 0)
        // Robolectric only records the effects made on SDK 29 and older, so the speaker's own handle is read.
        val (boosted, effect) = checkNotNull(speaker.boost)
        assertEquals(session, boosted)
        assertTrue(effect.enabled)
        assertEquals(1_000f, effect.targetGain, 0f)
        speaker.release()
    }

    private fun engineReady() {
        shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).onInitListener.onInit(TextToSpeech.SUCCESS)
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}
