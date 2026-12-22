package com.sysadmindoc.callshield.service.senior

import android.app.Application
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.SoundShape
import com.sysadmindoc.callshield.data.SoundTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        val session = params().getInt(TextToSpeech.Engine.KEY_PARAM_SESSION_ID)
        assertTrue("speech has its own audio session", session > 0)
        // Robolectric only records the effects made on SDK 29 and older, so the speaker's own handle is read.
        val tuned = checkNotNull(speaker.tuned)
        val effect = checkNotNull(tuned.loudness)
        assertEquals(session, tuned.id)
        assertNull("as recorded needs no equalizer", tuned.equalizer)
        assertFalse("full volume is the engine's own", params().containsKey(TextToSpeech.Engine.KEY_PARAM_VOLUME))
        assertTrue(effect.enabled)
        assertEquals(1_000f, effect.targetGain, 0f)
        speaker.release()
    }

    @Test
    fun `turned down below zero it speaks softer, with no session of its own`() {
        // #53
        val speaker = TtsSpeaker(application, SoundTuning(gainDb = -6))
        engineReady()

        speaker.speak("Call from Daughter") {}
        idle()

        assertEquals(0.501f, params().getFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME), 0.001f)
        assertNull(speaker.tuned)
        assertFalse(params().containsKey(TextToSpeech.Engine.KEY_PARAM_SESSION_ID))
        speaker.release()
    }

    @Test
    fun `a shape the phone's equalizer can't do still speaks with its boost`() {
        // #53: Robolectric's equalizer has no bands, the least a phone could offer.
        val speaker = TtsSpeaker(application, SoundTuning(gainDb = 10, shape = SoundShape.CLEARER_SPEECH))
        engineReady()

        speaker.speak("Call from Daughter") {}
        idle()

        assertEquals("Call from Daughter", shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).lastSpokenText)
        assertEquals(1_000f, checkNotNull(speaker.tuned?.loudness).targetGain, 0f)
        speaker.release()
    }

    private fun params() = checkNotNull(ShadowTextToSpeech.getLastParams())

    private fun engineReady() {
        shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).onInitListener.onInit(TextToSpeech.SUCCESS)
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}
