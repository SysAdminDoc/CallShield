package com.sysadmindoc.callshield.data

import androidx.datastore.preferences.core.mutablePreferencesOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeniorCareSettingsTest {
    @Test
    fun `everything is off on a new install`() {
        val settings = SeniorCareSettings.from(mutablePreferencesOf())

        assertEquals(SeniorCareSettings(), settings)
        assertFalse(settings.actsOnRing)
        assertFalse(settings.remindMissedCalls)
        assertEquals(60, settings.ringerFloorPercent)
        assertEquals(2, settings.reminderMinutes)
    }

    @Test
    fun `the first turn-on picks the recommended set and leaves the flash off`() {
        val prefs = mutablePreferencesOf()

        SeniorCareSettings.setEnabled(prefs, true)
        val settings = SeniorCareSettings.from(prefs)

        assertTrue(settings.keepRingerAudible)
        assertTrue(settings.ringLouder)
        assertTrue(settings.remindMissedCalls)
        assertTrue(settings.speakReminder)
        assertTrue(settings.announceCaller)
        assertTrue(settings.vibrateStrongly)
        assertFalse(settings.flash)
        assertFalse(settings.screenPulse)
        assertFalse(settings.turnOnSpeaker)
        assertFalse(settings.keepCallVolume)
        assertFalse(settings.playAttention)
    }

    @Test
    fun `turning the master off keeps the picks but nothing acts`() {
        val prefs = mutablePreferencesOf()
        SeniorCareSettings.setEnabled(prefs, true)

        SeniorCareSettings.setEnabled(prefs, false)
        val settings = SeniorCareSettings.from(prefs)

        assertTrue(settings.ringerFloor)
        assertTrue(settings.speakCaller)
        assertFalse(settings.actsOnRing)
        assertFalse(settings.remindMissedCalls)
        assertFalse(settings.speakReminder)
    }

    @Test
    fun `turning the master on again keeps the user's own picks`() {
        val prefs = mutablePreferencesOf()
        SeniorCareSettings.setEnabled(prefs, true)
        prefs[SpamRepository.KEY_SENIOR_SPEAK_CALLER] = false
        prefs[SpamRepository.KEY_SENIOR_FLASH] = true
        SeniorCareSettings.setEnabled(prefs, false)

        SeniorCareSettings.setEnabled(prefs, true)
        val settings = SeniorCareSettings.from(prefs)

        assertFalse(settings.announceCaller)
        assertTrue(settings.flash)
        assertTrue(settings.keepRingerAudible)
    }

    @Test
    fun `an aid picked before the master was ever on is kept as the only pick`() {
        val prefs = mutablePreferencesOf(SpamRepository.KEY_SENIOR_FLASH to true)

        SeniorCareSettings.setEnabled(prefs, true)
        val settings = SeniorCareSettings.from(prefs)

        assertTrue(settings.flash)
        assertFalse(settings.keepRingerAudible)
        assertFalse(settings.remindMissedCalls)
    }

    @Test
    fun `stored numbers outside the choices come back in range`() {
        val prefs =
            mutablePreferencesOf(
                SpamRepository.KEY_SENIOR_RINGER_FLOOR_PERCENT to 150,
                SpamRepository.KEY_SENIOR_ESCALATE_AFTER_SECONDS to 1,
                SpamRepository.KEY_SENIOR_REMINDER_MINUTES to 3,
                SpamRepository.KEY_SENIOR_CALL_VOLUME_PERCENT to 5,
                SpamRepository.KEY_SENIOR_NIGHT_START to -5,
                SpamRepository.KEY_SENIOR_NIGHT_END to 1_440,
                SpamRepository.KEY_SENIOR_NIGHT_CAP_PERCENT to 90,
            )

        val settings = SeniorCareSettings.from(prefs)

        assertEquals(100, settings.ringerFloorPercent)
        assertEquals(5, settings.escalateAfterSeconds)
        assertEquals(2, settings.reminderMinutes)
        assertEquals(30, settings.callVolumePercent)
        assertEquals(0, settings.nightStartMinutes)
        assertEquals(1_439, settings.nightEndMinutes)
        assertEquals(60, settings.nightCapPercent)
        assertEquals(1, SeniorCareSettings(reminderMinutes = 0).sanitized().reminderMinutes)
        assertEquals(5, SeniorCareSettings(reminderMinutes = 60).sanitized().reminderMinutes)
    }

    @Test
    fun `written settings read back the same`() {
        val settings =
            SeniorCareSettings(
                enabled = true,
                ringerFloor = true,
                ringerFloorPercent = 70,
                escalatingRing = true,
                escalateAfterSeconds = 17,
                missedCallReminders = true,
                reminderMinutes = 1,
                spokenReminder = false,
                flashAlerts = true,
                speakCaller = false,
                strongVibration = true,
                hideBlockButtons = true,
                speakerOnAnswer = true,
                callVolumeFloor = true,
                callVolumePercent = 90,
                pulseScreen = true,
                attentionSound = true,
                attentionSounds = setOf("horn", "sonar"),
                ownSounds = listOf(OwnSound("ring-a.mp3", "Doorbell", picked = false), OwnSound("ring-b.ogg", "Grandma's bell")),
                attentionRotation = AttentionRotation.TWO_WEEKS,
                attentionSince = 20_000,
                varyReminders = true,
                reminderCard = true,
                recentsEndReminders = true,
                vibrationPattern = VibrationPattern.SOS,
                soundGainDb = -4,
                soundShape = SoundShape.THROUGH_WALLS,
                speechEngine = "com.github.olga_yakovleva.rhvoice.android",
                softerAtNight = true,
                nightStartMinutes = 1_290,
                nightEndMinutes = 390,
                nightCapPercent = 30,
                nightTrustedExempt = false,
                reminderRecording = "ring-c.m4a",
            )
        val prefs = mutablePreferencesOf()

        settings.writeTo(prefs)

        assertEquals(settings, SeniorCareSettings.from(prefs))
        assertEquals(34, prefs.asMap().size)
    }

    /** #76: the engine is an app's package; a backup carrying anything else falls back to the phone's default. */
    @Test
    fun `a speech engine that isn't a package name is dropped`() {
        assertEquals("", SeniorCareSettings(speechEngine = "rm -rf /").sanitized().speechEngine)
        assertEquals("", SeniorCareSettings(speechEngine = "notapackage").sanitized().speechEngine)
        assertEquals("", SeniorCareSettings(speechEngine = "a." + "b".repeat(300)).sanitized().speechEngine)
        assertEquals("com.google.android.tts", SeniorCareSettings(speechEngine = " com.google.android.tts ").sanitized().speechEngine)
    }

    /** #53: a choice of its own, like the flash, and it has to have something to play. */
    @Test
    fun `the attention sound acts only with the master on and a sound picked`() {
        val on = SeniorCareSettings(enabled = true, attentionSound = true)

        assertEquals("one is picked to start with", listOf("twin_bell"), on.attentionPicks)
        assertTrue(on.playAttention)
        assertTrue(on.actsOnRing)
        assertFalse(on.copy(enabled = false).playAttention)
        assertFalse(on.copy(attentionSounds = emptySet()).playAttention)
        assertFalse(on.copy(attentionSounds = emptySet()).actsOnRing)
        assertTrue(on.copy(attentionSounds = emptySet(), ownSounds = listOf(OwnSound("ring-a.mp3", "Doorbell"))).playAttention)
    }

    @Test
    fun `the picks keep the list's order and pass over what isn't ticked or known`() {
        val settings =
            SeniorCareSettings(
                attentionSounds = setOf("two_tone", "foghorn", "horn"),
                ownSounds =
                    listOf(
                        OwnSound("ring-a.mp3", "A"),
                        OwnSound("ring-b.mp3", "B", picked = false),
                        OwnSound("ring-c.mp3", "C"),
                    ),
            ).sanitized()

        assertEquals(listOf("horn", "two_tone", "ring-a.mp3", "ring-c.mp3"), settings.attentionPicks)
    }

    @Test
    fun `no more than five own sounds are kept`() {
        val many = (1..8).map { OwnSound("ring-$it.mp3", "Sound $it") }

        assertEquals(5, SeniorCareSettings(ownSounds = many + many).sanitized().ownSounds.size)
    }

    /** #53: the screen pulse is an aid that acts on the ring, and only while the master is on. */
    @Test
    fun `the screen pulse acts on the ring only while the master is on`() {
        assertTrue(SeniorCareSettings(enabled = true, pulseScreen = true).screenPulse)
        assertTrue(SeniorCareSettings(enabled = true, pulseScreen = true).actsOnRing)
        assertFalse(SeniorCareSettings(enabled = false, pulseScreen = true).screenPulse)
        assertEquals(
            SeniorCareSettings(enabled = true, pulseScreen = true),
            BackupRestore.BackupSeniorCare.of(SeniorCareSettings(enabled = true, pulseScreen = true)).toSettings(),
        )
    }

    @Test
    fun `the speaker switch acts only while the master is on`() {
        assertTrue(SeniorCareSettings(enabled = true, speakerOnAnswer = true).turnOnSpeaker)
        assertFalse(SeniorCareSettings(enabled = false, speakerOnAnswer = true).turnOnSpeaker)
    }

    @Test
    fun `the call volume floor acts only while the master is on`() {
        assertTrue(SeniorCareSettings(enabled = true, callVolumeFloor = true).keepCallVolume)
        assertFalse(SeniorCareSettings(enabled = false, callVolumeFloor = true).keepCallVolume)
    }

    @Test
    fun `a ring wait saved in fives still reads back, and any second between is kept`() {
        // #59: the wait now moves a second at a time.
        assertEquals(1, SeniorCareSettings.ESCALATE_STEP_SECONDS)
        listOf(5, 10, 15, 20, 25, 30, 6, 17, 29).forEach { seconds ->
            val prefs = mutablePreferencesOf(SpamRepository.KEY_SENIOR_ESCALATE_AFTER_SECONDS to seconds)
            assertEquals(seconds, SeniorCareSettings.from(prefs).escalateAfterSeconds)
        }
    }

    @Test
    fun `a spoken reminder needs reminders on`() {
        val settings = SeniorCareSettings(enabled = true, missedCallReminders = false, spokenReminder = true)

        assertFalse(settings.speakReminder)
    }

    /** #53: on its own it still needs the ring followed; it's no part of what the master turns on. */
    @Test
    fun `softer at night acts on the ring only while the master is on`() {
        assertTrue(SeniorCareSettings(enabled = true, softerAtNight = true).actsOnRing)
        assertFalse(SeniorCareSettings(enabled = false, softerAtNight = true).actsOnRing)

        val prefs = mutablePreferencesOf()
        SeniorCareSettings.setEnabled(prefs, true)
        assertFalse(SeniorCareSettings.from(prefs).softerAtNight)
    }
}
