package com.sysadmindoc.callshield.service.senior

import android.app.Application
import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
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
        /** Android 17 without a visible screen or a foreground service: changes are dropped, or thrown back under its test switch. */
        val blocked: Boolean = false,
        val throwBlocked: Boolean = false,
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
            if (throwBlocked) throw IllegalStateException("AudioHardening")
            if (blocked) return
            levels[stream] = index
            writes += stream to index
            ringerMode = AudioManager.RINGER_MODE_NORMAL
        }

        override fun setRingerModeNormal() {
            if (ringerMode == AudioManager.RINGER_MODE_SILENT && (refuseSilentExit || !policyAccess)) {
                throw SecurityException("Not allowed to change Do Not Disturb state")
            }
            if (blocked) return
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

    private class FakeMemory : RingerFloor.Memory {
        val raises = mutableMapOf<Int, RingerFloor.Raise>()

        override fun load(stream: Int): RingerFloor.Raise? = raises[stream]

        override fun save(
            stream: Int,
            raise: RingerFloor.Raise,
        ) {
            raises[stream] = raise
        }

        override fun clear() = raises.clear()

        override var refused: Boolean = false
    }

    /** Android 17 drops a volume change from the background without a word, and the floor used to call that RAISED. */
    @Test
    fun `a change Android drops or throws back reads as refused, and nothing is remembered`() {
        listOf(FakeAudio(ring = 2, blocked = true), FakeAudio(ring = 2, throwBlocked = true)).forEach { audio ->
            val memory = FakeMemory()

            assertEquals(RingerFloor.Outcome.REFUSED, RingerFloor.apply(audio, 60, memory = memory))

            assertEquals(2, audio.levels[AudioManager.STREAM_RING])
            assertEquals(emptyMap<Int, RingerFloor.Raise>(), memory.raises)
        }
        val vibrating = FakeAudio(ringerMode = AudioManager.RINGER_MODE_VIBRATE, ring = 13, notification = 12, blocked = true)
        assertEquals(RingerFloor.Outcome.REFUSED, RingerFloor.apply(vibrating, 60))
    }

    @Test
    fun `turned off, the floor puts back the volume it first found`() {
        val audio = FakeAudio(ring = 6, notification = 3)
        val memory = FakeMemory()
        RingerFloor.apply(audio, 60, memory = memory)
        // Pushed down in a pocket and raised again: what it first found still counts.
        audio.levels[AudioManager.STREAM_RING] = 1
        RingerFloor.apply(audio, 60, memory = memory)
        assertEquals(9, audio.levels[AudioManager.STREAM_RING])

        RingerFloor.release(audio, memory)

        assertEquals(6, audio.levels[AudioManager.STREAM_RING])
        assertEquals(3, audio.levels[AudioManager.STREAM_NOTIFICATION])
        assertEquals(emptyMap<Int, RingerFloor.Raise>(), memory.raises)
    }

    @Test
    fun `turned off, the floor leaves a volume picked since`() {
        val audio = FakeAudio(ring = 6, notification = 14)
        val memory = FakeMemory()
        RingerFloor.apply(audio, 60, memory = memory)
        audio.levels[AudioManager.STREAM_RING] = 12

        RingerFloor.release(audio, memory)

        assertEquals(12, audio.levels[AudioManager.STREAM_RING])
        assertEquals("never raised", 14, audio.levels[AudioManager.STREAM_NOTIFICATION])
    }

    @Test
    fun `turned off while the phone is muted, the floor waits to put the volume back`() {
        listOf<(FakeAudio, Boolean) -> Unit>(
            { audio, on -> audio.ringerMode = if (on) AudioManager.RINGER_MODE_VIBRATE else AudioManager.RINGER_MODE_NORMAL },
            { audio, on -> audio.ringerMode = if (on) AudioManager.RINGER_MODE_SILENT else AudioManager.RINGER_MODE_NORMAL },
            { audio, on -> audio.doNotDisturb = on },
        ).forEach { quiet ->
            val audio = FakeAudio(ring = 6, notification = 3)
            val memory = FakeMemory()
            RingerFloor.apply(audio, 60, memory = memory)

            quiet(audio, true)
            RingerFloor.release(audio, memory)
            assertEquals("still raised under the mute", 9, audio.levels[AudioManager.STREAM_RING])

            quiet(audio, false)
            RingerFloor.release(audio, memory)
            assertEquals(6, audio.levels[AudioManager.STREAM_RING])
            assertEquals(3, audio.levels[AudioManager.STREAM_NOTIFICATION])
            assertEquals(emptyMap<Int, RingerFloor.Raise>(), memory.raises)
        }
    }

    @Test
    fun `a phone with fixed volume is left alone`() {
        val audio = FakeAudio(volumeFixed = true, ring = 0)

        assertEquals(RingerFloor.Outcome.FIXED_VOLUME, RingerFloor.apply(audio, 60))

        assertEquals(emptyList<Pair<Int, Int>>(), audio.writes)
    }

    /** #53: the cap rounds down where the floor rounds up, and never mutes. */
    @Test
    fun `the cap is the step at or below the percentage and never zero`() {
        assertEquals(6, RingerFloor.capIndex(15, 40))
        assertEquals(2, RingerFloor.capIndex(7, 40))
        assertEquals(1, RingerFloor.capIndex(3, 20))
        assertEquals(0, RingerFloor.capIndex(0, 40))
    }

    @Test
    fun `at night the floor stops at the cap and leaves a louder ring to the call`() {
        val audio = FakeAudio(ring = 2, notification = 12)

        assertEquals(RingerFloor.Outcome.RAISED, RingerFloor.apply(audio, 60, capPercent = 40))

        assertEquals(6, audio.levels[AudioManager.STREAM_RING])
        assertEquals("the floor never turns anything down", 12, audio.levels[AudioManager.STREAM_NOTIFICATION])
    }

    @Test
    fun `a call that has to stay soft leaves a muted ringer muted`() {
        listOf(AudioManager.RINGER_MODE_VIBRATE, AudioManager.RINGER_MODE_SILENT).forEach { mode ->
            val audio = FakeAudio(ringerMode = mode, policyAccess = true)

            assertEquals(RingerFloor.Outcome.LEFT_MUTED, RingerFloor.apply(audio, 60, capPercent = 40, unmute = false))

            assertEquals(mode, audio.ringerMode)
            assertEquals(emptyList<Pair<Int, Int>>(), audio.writes)
        }
        val quietStream = FakeAudio(ring = 0, notification = 2)
        RingerFloor.apply(quietStream, 60, capPercent = 40, unmute = false)
        assertEquals(0, quietStream.levels[AudioManager.STREAM_RING])
        assertEquals(6, quietStream.levels[AudioManager.STREAM_NOTIFICATION])
    }
}
