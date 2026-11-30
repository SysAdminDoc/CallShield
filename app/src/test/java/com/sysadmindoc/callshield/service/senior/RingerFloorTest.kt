package com.sysadmindoc.callshield.service.senior

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Test

class RingerFloorTest {
    private class FakeAudio(
        override var ringerMode: Int = AudioManager.RINGER_MODE_NORMAL,
        override var doNotDisturb: Boolean = false,
        override var policyAccess: Boolean = false,
        override var volumeFixed: Boolean = false,
        val max: Int = 15,
        ring: Int = 3,
        notification: Int = 3,
        val refuseSilentExit: Boolean = false,
    ) : RingerFloor.Audio {
        val levels = mutableMapOf(AudioManager.STREAM_RING to ring, AudioManager.STREAM_NOTIFICATION to notification)
        val writes = mutableListOf<Pair<Int, Int>>()

        // Android reports a muted stream as 0 while the ringer is Silent or Vibrate.
        override fun volume(stream: Int): Int = if (ringerMode == AudioManager.RINGER_MODE_NORMAL) levels.getValue(stream) else 0

        override fun maxVolume(stream: Int): Int = max

        override fun setVolume(
            stream: Int,
            index: Int,
        ) {
            if (ringerMode == AudioManager.RINGER_MODE_SILENT && !policyAccess) throw SecurityException("zen")
            levels[stream] = index
            writes += stream to index
            ringerMode = AudioManager.RINGER_MODE_NORMAL
        }

        override fun setRingerModeNormal() {
            if (ringerMode == AudioManager.RINGER_MODE_SILENT && (refuseSilentExit || !policyAccess)) {
                throw SecurityException("Not allowed to change Do Not Disturb state")
            }
            ringerMode = AudioManager.RINGER_MODE_NORMAL
        }
    }

    @Test
    fun `the floor is the step at or above the percentage and never zero`() {
        assertEquals(9, RingerFloor.floorIndex(15, 60))
        assertEquals(5, RingerFloor.floorIndex(7, 60))
        assertEquals(7, RingerFloor.floorIndex(7, 100))
        assertEquals(1, RingerFloor.floorIndex(3, 1))
        assertEquals(0, RingerFloor.floorIndex(0, 60))
    }

    @Test
    fun `a ring and notification volume below the floor go up to it`() {
        val audio = FakeAudio(ring = 2, notification = 4)

        assertEquals(RingerFloor.Outcome.RAISED, RingerFloor.apply(audio, 60))

        assertEquals(9, audio.levels[AudioManager.STREAM_RING])
        assertEquals(9, audio.levels[AudioManager.STREAM_NOTIFICATION])
    }

    @Test
    fun `a volume already above the floor is left where the user put it`() {
        val audio = FakeAudio(ring = 14, notification = 10)

        assertEquals(RingerFloor.Outcome.ALREADY_AUDIBLE, RingerFloor.apply(audio, 60))

        assertEquals(emptyList<Pair<Int, Int>>(), audio.writes)
        assertEquals(14, audio.levels[AudioManager.STREAM_RING])
    }

    @Test
    fun `vibrate goes back to normal without a grant and keeps a louder ring`() {
        val audio = FakeAudio(ringerMode = AudioManager.RINGER_MODE_VIBRATE, ring = 13, notification = 12)

        assertEquals(RingerFloor.Outcome.RAISED, RingerFloor.apply(audio, 60))

        assertEquals(AudioManager.RINGER_MODE_NORMAL, audio.ringerMode)
        assertEquals(13, audio.levels[AudioManager.STREAM_RING])
        assertEquals(emptyList<Pair<Int, Int>>(), audio.writes)
    }

    @Test
    fun `silent without notification policy access is left silent`() {
        val audio = FakeAudio(ringerMode = AudioManager.RINGER_MODE_SILENT)

        assertEquals(RingerFloor.Outcome.SILENT_NEEDS_ACCESS, RingerFloor.apply(audio, 60))

        assertEquals(AudioManager.RINGER_MODE_SILENT, audio.ringerMode)
        assertEquals(emptyList<Pair<Int, Int>>(), audio.writes)
    }

    @Test
    fun `silent with the grant goes back to an audible ring`() {
        val audio = FakeAudio(ringerMode = AudioManager.RINGER_MODE_SILENT, policyAccess = true, ring = 1)

        assertEquals(RingerFloor.Outcome.RAISED, RingerFloor.apply(audio, 60))

        assertEquals(AudioManager.RINGER_MODE_NORMAL, audio.ringerMode)
        assertEquals(9, audio.levels[AudioManager.STREAM_RING])
    }

    @Test
    fun `a refusal from Android reads as needing the grant instead of crashing`() {
        val audio = FakeAudio(ringerMode = AudioManager.RINGER_MODE_SILENT, policyAccess = true, refuseSilentExit = true)

        assertEquals(RingerFloor.Outcome.SILENT_NEEDS_ACCESS, RingerFloor.apply(audio, 60))
    }

    @Test
    fun `do not disturb is never touched, even with the grant`() {
        val audio = FakeAudio(doNotDisturb = true, policyAccess = true, ring = 0)

        assertEquals(RingerFloor.Outcome.DO_NOT_DISTURB, RingerFloor.apply(audio, 60))

        assertEquals(emptyList<Pair<Int, Int>>(), audio.writes)
    }

    @Test
    fun `a phone with fixed volume is left alone`() {
        val audio = FakeAudio(volumeFixed = true, ring = 0)

        assertEquals(RingerFloor.Outcome.FIXED_VOLUME, RingerFloor.apply(audio, 60))

        assertEquals(emptyList<Pair<Int, Int>>(), audio.writes)
    }
}
