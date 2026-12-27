package com.sysadmindoc.callshield.service.senior

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SpeechEnginesTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    /** #76: the chooser offers each engine once, by the name it shows in Android's own settings. */
    @Test
    fun `each installed engine is listed once by its name`() {
        engine("com.google.android.tts", "com.google.android.tts.service.GoogleTTSService", "Speech Services by Google")
        engine("com.google.android.tts", "com.google.android.tts.service.LegacyService", "Speech Services by Google")
        engine("com.github.olga_yakovleva.rhvoice.android", "com.github.olga_yakovleva.rhvoice.android.RHVoiceService", "RHVoice")

        assertEquals(
            listOf(
                SpeechEngine("com.github.olga_yakovleva.rhvoice.android", "RHVoice"),
                SpeechEngine("com.google.android.tts", "Speech Services by Google"),
            ),
            SpeechEngines.installed(context),
        )
    }

    private fun engine(
        packageName: String,
        service: String,
        label: String,
    ) {
        shadowOf(context.packageManager).addResolveInfoForIntent(
            Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE),
            ResolveInfo().apply {
                serviceInfo =
                    ServiceInfo().apply {
                        this.packageName = packageName
                        name = service
                        nonLocalizedLabel = label
                        applicationInfo = ApplicationInfo().apply { this.packageName = packageName }
                    }
            },
        )
    }
}
