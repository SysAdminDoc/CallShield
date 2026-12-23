package com.sysadmindoc.callshield.service.senior

import com.sysadmindoc.callshield.data.SeniorCareSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeniorRingSessionTest {
    private var now = 1_000_000L

    private inner class FakeScheduler : SeniorRingSession.Scheduler {
        val tasks = mutableListOf<Pair<Long, () -> Unit>>()

        override fun postDelayed(
            delayMillis: Long,
            task: () -> Unit,
        ) {
            tasks += (now + delayMillis) to task
        }

        override fun cancelAll() = tasks.clear()

        fun advance(millis: Long) {
            val until = now + millis
            while (true) {
                val next = tasks.filter { it.first <= until }.minByOrNull { it.first } ?: break
                tasks.remove(next)
                now = next.first
                next.second()
            }
            now = until
        }
    }

    private class FakeAudio(
        var playing: Boolean = false,
        var dnd: Boolean = false,
        var volume: Int = 5,
        val max: Int = 15,
    ) : SeniorRingSession.RingAudio {
        val writes = mutableListOf<Int>()

        override fun ringtonePlaying() = playing

        override fun doNotDisturb() = dnd

        override fun ringVolume() = volume

        override fun maxRingVolume() = max

        override fun setRingVolume(index: Int) {
            volume = index
            writes += index
        }
    }

    private class FakeMemory : SeniorRingSession.VolumeMemory {
        var saved: Pair<Int, Int>? = null

        override fun save(
            from: Int,
            to: Int,
        ) {
            saved = from to to
        }

        override fun load() = saved

        override fun clear() {
            saved = null
        }
    }

    private class FakeSpeaker : SeniorRingSession.Speaker {
        val said = mutableListOf<String>()
        var pending: (() -> Unit)? = null
        var stops = 0
        var released = false

        override fun speak(
            text: String,
            onDone: () -> Unit,
        ) {
            said += text
            pending = onDone
        }

        fun finish() {
            pending?.invoke()
            pending = null
        }

        override fun stop() {
            stops++
            finish()
        }

        override fun release() {
            released = true
            finish()
        }
    }

    private class FakeLight : SeniorRingSession.Light {
        var on = false
        var starts = 0

        override fun start() {
            on = true
            starts++
        }

        override fun stop() {
            on = false
        }
    }

    private class FakeHaptics : SeniorRingSession.Haptics {
        var on = false

        override fun startRing() {
            on = true
        }

        override fun stop() {
            on = false
        }
    }

    private class FakeClip : SeniorRingSession.ClipPlayer {
        var plays = 0
        var stops = 0
        var released = false
        private var pending: ((Boolean) -> Unit)? = null

        override fun play(onDone: (Boolean) -> Unit) {
            plays++
            pending = onDone
        }

        fun finish(played: Boolean = true) {
            val done = pending
            pending = null
            done?.invoke(played)
        }

        override fun stop() {
            stops++
            finish()
        }

        override fun release() {
            released = true
            finish()
        }
    }

    private val all =
        SeniorCareSettings(
            enabled = true,
            escalatingRing = true,
            escalateAfterSeconds = 10,
            flashAlerts = true,
            speakCaller = true,
            strongVibration = true,
        )
    private val scheduler = FakeScheduler()
    private val audio = FakeAudio()
    private val memory = FakeMemory()
    private val speaker = FakeSpeaker()
    private val light = FakeLight()
    private val haptics = FakeHaptics()

    private fun session(settings: SeniorCareSettings = all) = SeniorRingSession(settings, scheduler, { now }, audio, memory, speaker, light, haptics)

    @Test
    fun `the caller is announced once the ringtone is heard and again after a pause`() {
        val session = session()
        session.start()
        session.announce("Call from Daughter")
        audio.playing = true

        scheduler.advance(1_000)
        assertEquals(emptyList<String>(), speaker.said)
        scheduler.advance(1_500)
        assertEquals(listOf("Call from Daughter"), speaker.said)

        speaker.finish()
        scheduler.advance(3_000)
        assertEquals(1, speaker.said.size)
        scheduler.advance(1_500)
        assertEquals(2, speaker.said.size)
    }

    @Test
    fun `nothing is spoken while no ringtone plays, as on silent, vibrate or do not disturb`() {
        val session = session()
        session.start()
        session.announce("Call from Daughter")

        scheduler.advance(20_000)

        assertEquals(emptyList<String>(), speaker.said)
        assertEquals(emptyList<Int>(), audio.writes)
    }

    @Test
    fun `the ring steps up to the top after the wait and comes back down when the call ends`() {
        val session = session()
        session.start()
        audio.playing = true

        scheduler.advance(9_000)
        assertEquals(emptyList<Int>(), audio.writes)
        scheduler.advance(4_000)
        assertEquals(15, audio.volume)
        assertTrue("stepped, not jumped", audio.writes.size > 2)
        assertEquals(5 to 15, memory.saved)

        session.end()
        assertEquals(5, audio.volume)
        assertNull(memory.saved)
    }

    @Test
    fun `a volume-key silence stops speech and the louder ring and is never undone`() {
        val session = session()
        session.start()
        session.announce("Call from Daughter")
        audio.playing = true
        scheduler.advance(11_000)
        val raisedTo = audio.volume
        assertTrue(raisedTo > 5)

        // Android silenced the ringtone; the call still rings.
        audio.playing = false
        scheduler.advance(500)
        assertTrue(session.isSilenced)
        val writes = audio.writes.size
        val said = speaker.said.size

        scheduler.advance(30_000)
        assertEquals(writes, audio.writes.size)
        assertEquals(said, speaker.said.size)
        assertTrue("the vibration stays", haptics.on)
        assertTrue("the flash stays", light.on)

        session.end()
        assertEquals("the raised ring comes back down at the end", 5, audio.volume)
    }

    @Test
    fun `speech in progress is cut off by a silence`() {
        val session = session()
        session.start()
        session.announce("Unknown caller")
        audio.playing = true
        scheduler.advance(2_500)
        assertEquals(1, speaker.said.size)

        audio.playing = false
        scheduler.advance(500)

        assertEquals(1, speaker.stops)
    }

    @Test
    fun `a ring turned up by someone else during the ring is left alone`() {
        val session = session()
        session.start()
        audio.playing = true
        scheduler.advance(10_500)
        audio.volume = 14
        val writes = audio.writes.size

        scheduler.advance(5_000)
        session.end()

        assertEquals(writes, audio.writes.size)
        assertEquals(14, audio.volume)
    }

    @Test
    fun `a raised ring pulled back down while the ringtone still plays goes back up`() {
        // #67: the climb started, then the ring dropped back to the quiet level it
        // started from while the phone kept ringing. A volume key silences the
        // ringtone instead of turning it down, so a drop with the ringtone still
        // playing isn't the person asking for quiet.
        val session = session()
        session.start()
        audio.playing = true
        scheduler.advance(11_000)
        val raisedTo = audio.volume
        assertTrue(raisedTo > 5)

        audio.volume = 5
        scheduler.advance(500)
        assertTrue("the ring went back up, at ${audio.volume}", audio.volume >= raisedTo)

        scheduler.advance(5_000)
        assertEquals(15, audio.volume)
        audio.volume = 5
        scheduler.advance(500)
        assertEquals("held at the top once it got there", 15, audio.volume)

        session.end()
        assertEquals(5, audio.volume)
    }

    @Test
    fun `a ring already at the top or muted is not raised`() {
        audio.volume = 15
        val session = session()
        session.start()
        audio.playing = true
        scheduler.advance(20_000)
        session.end()

        assertEquals(emptyList<Int>(), audio.writes)
        assertNull(memory.saved)
    }

    @Test
    fun `a raised volume left by a process that died is put back`() {
        memory.saved = 4 to 15
        audio.volume = 15

        SeniorRingSession.restore(audio, memory)

        assertEquals(4, audio.volume)
        assertNull(memory.saved)
    }

    @Test
    fun `a raised volume left on a phone that's muted now waits for the ringer to come back`() {
        memory.saved = 4 to 15
        // A muted ring reads 0, whatever its level is.
        audio.volume = 0
        SeniorRingSession.restore(audio, memory)
        assertEquals("setting a volume would unmute it", emptyList<Int>(), audio.writes)

        audio.volume = 15
        SeniorRingSession.restore(audio, memory)
        assertEquals(4, audio.volume)
        assertNull(memory.saved)
    }

    @Test
    fun `a saved volume the user has since moved is only forgotten`() {
        memory.saved = 4 to 15
        audio.volume = 9

        SeniorRingSession.restore(audio, memory)

        assertEquals(9, audio.volume)
        assertNull(memory.saved)
    }

    @Test
    fun `the strong vibration starts after Telecom's own and stops with the call`() {
        val session = session()
        session.start()
        scheduler.advance(1_000)
        assertFalse(haptics.on)
        scheduler.advance(600)
        assertTrue(haptics.on)

        session.end()

        assertFalse(haptics.on)
        assertTrue(speaker.released)
    }

    @Test
    fun `the flash waits for the ringtone while do not disturb is on`() {
        audio.dnd = true
        val session = session()
        session.start()
        scheduler.advance(2_000)
        assertFalse(light.on)

        audio.playing = true
        scheduler.advance(500)
        assertTrue(light.on)

        session.end()
        assertFalse(light.on)
    }

    @Test
    fun `the flash starts at once when nothing holds calls back`() {
        session().start()

        assertTrue(light.on)
        assertEquals(1, light.starts)
    }

    @Test
    fun `aids that are off do nothing`() {
        val session = session(SeniorCareSettings(enabled = true, ringerFloor = true))
        session.start()
        session.announce("Call from Daughter")
        audio.playing = true

        scheduler.advance(30_000)
        session.end()

        assertEquals(emptyList<String>(), speaker.said)
        assertEquals(emptyList<Int>(), audio.writes)
        assertFalse(light.on)
        assertEquals(0, light.starts)
        assertFalse(haptics.on)
    }

    @Test
    fun `a ring whose end never arrives stops by itself`() {
        val session = session()
        session.start()
        audio.playing = true

        scheduler.advance(SeniorRingSession.MAX_RING_MS + 1_000)

        assertTrue(session.isEnded)
        assertFalse(light.on)
        assertEquals(5, audio.volume)
        assertTrue(scheduler.tasks.isEmpty())
    }

    /** #60: a trusted person's own sound takes the spoken name's slot, on the same timing. */
    @Test
    fun `a trusted person's ring sound plays in place of the spoken name, again after a pause`() {
        val clip = FakeClip()
        val session = session()
        session.start()
        session.announce("Call from Rosa")
        session.useClip(clip)
        audio.playing = true

        scheduler.advance(2_500)
        assertEquals(1, clip.plays)
        clip.finish()
        scheduler.advance(3_000)
        assertEquals(1, clip.plays)
        scheduler.advance(1_500)
        assertEquals(2, clip.plays)
        assertEquals(emptyList<String>(), speaker.said)
    }

    @Test
    fun `a ring sound that won't play hands the slot back to the spoken name`() {
        val clip = FakeClip()
        val session = session()
        session.start()
        session.announce("Call from Rosa")
        session.useClip(clip)
        audio.playing = true
        scheduler.advance(2_500)

        clip.finish(played = false)
        scheduler.advance(500)

        assertTrue(clip.released)
        assertFalse(session.playsClip)
        assertEquals(listOf("Call from Rosa"), speaker.said)
    }

    @Test
    fun `the ring sound plays with the spoken name switched off`() {
        val clip = FakeClip()
        val session = SeniorRingSession(all.copy(speakCaller = false), scheduler, { now }, audio, memory, null, light, haptics)
        session.start()
        session.useClip(clip)
        audio.playing = true

        scheduler.advance(2_500)

        assertEquals(1, clip.plays)
    }

    @Test
    fun `the ring sound stays quiet with no ringtone, stops on a silence and goes with the call`() {
        val clip = FakeClip()
        val session = session()
        session.start()
        session.useClip(clip)

        scheduler.advance(5_000)
        assertEquals("silent, vibrate or do not disturb", 0, clip.plays)
        audio.playing = true
        scheduler.advance(2_000)
        assertEquals(1, clip.plays)
        audio.playing = false
        scheduler.advance(500)
        assertTrue(session.isSilenced)
        assertEquals(1, clip.stops)
        audio.playing = true
        scheduler.advance(10_000)
        assertEquals("a silence is never undone", 1, clip.plays)

        session.end()
        assertTrue(clip.released)
    }

    @Test
    fun `a ring sound that arrives after the call ended is let go at once`() {
        val clip = FakeClip()
        val session = session()
        session.start()
        session.end()

        session.useClip(clip)

        assertTrue(clip.released)
        assertFalse(session.playsClip)
    }

    /** #53: the attention sound shares the slot with the spoken name. */
    private fun attentionSession(
        attention: FakeClip,
        settings: SeniorCareSettings = all.copy(attentionSound = true),
    ) = SeniorRingSession(settings, scheduler, { now }, audio, memory, speaker, light, haptics, attention = attention)

    @Test
    fun `the attention sound and the spoken name take turns`() {
        val attention = FakeClip()
        val session = attentionSession(attention)
        session.start()
        session.announce("Call from Daughter")
        audio.playing = true

        scheduler.advance(2_500)
        assertEquals(1, attention.plays)
        assertEquals("never both at once", emptyList<String>(), speaker.said)

        attention.finish()
        scheduler.advance(1_500)
        assertEquals("the name follows the sound", 1, speaker.said.size)
        assertEquals(1, attention.plays)

        speaker.finish()
        scheduler.advance(3_000)
        assertEquals("the ringtone is heard in between", 1, attention.plays)
        scheduler.advance(1_500)
        assertEquals(2, attention.plays)

        attention.finish()
        scheduler.advance(1_500)
        assertEquals(2, speaker.said.size)
    }

    @Test
    fun `the attention sound plays alone when the name isn't spoken or isn't known`() {
        val attention = FakeClip()
        val session = attentionSession(attention, all.copy(attentionSound = true, speakCaller = false))
        session.start()
        session.announce("Call from Daughter")
        audio.playing = true

        scheduler.advance(2_500)
        attention.finish()
        scheduler.advance(3_000)
        assertEquals("with the usual pause", 1, attention.plays)
        scheduler.advance(1_500)

        assertEquals(2, attention.plays)
        assertEquals(emptyList<String>(), speaker.said)
    }

    @Test
    fun `a trusted person's own ring sound keeps the slot to itself`() {
        val attention = FakeClip()
        val clip = FakeClip()
        val session = attentionSession(attention)
        session.start()
        audio.playing = true
        scheduler.advance(2_500)
        assertEquals("the caller wasn't known yet", 1, attention.plays)

        session.announce("Call from Rosa")
        session.useClip(clip)
        assertEquals("cut short for the person's own", 1, attention.stops)
        repeat(3) {
            scheduler.advance(5_000)
            clip.finish()
        }

        assertEquals(3, clip.plays)
        assertEquals(1, attention.plays)
        assertEquals(emptyList<String>(), speaker.said)
    }

    @Test
    fun `a silence stops the attention sound and it never comes back`() {
        val attention = FakeClip()
        val session = attentionSession(attention)
        session.start()
        audio.playing = true
        scheduler.advance(2_500)
        assertEquals(1, attention.plays)

        audio.playing = false
        scheduler.advance(500)
        assertEquals(1, attention.stops)
        audio.playing = true
        scheduler.advance(20_000)
        assertEquals(1, attention.plays)

        session.end()
        assertTrue(attention.released)
    }

    @Test
    fun `the attention sound stays quiet while no ringtone plays`() {
        val attention = FakeClip()
        val session = attentionSession(attention)
        session.start()

        scheduler.advance(20_000)

        assertEquals("silent, vibrate or do not disturb", 0, attention.plays)
        session.end()
        assertTrue(attention.released)
    }

    @Test
    fun `an attention sound that won't play leaves the slot to the name`() {
        val attention = FakeClip()
        val session = attentionSession(attention)
        session.start()
        session.announce("Call from Daughter")
        audio.playing = true
        scheduler.advance(2_500)

        attention.finish(played = false)
        scheduler.advance(500)
        assertTrue(attention.released)
        assertEquals(listOf("Call from Daughter"), speaker.said)

        speaker.finish()
        scheduler.advance(4_500)
        assertEquals(2, speaker.said.size)
        assertEquals(1, attention.plays)
    }

    /** #53: the screen pulse follows the flash, and ends with the ring: answered, hung up or stopped. */
    @Test
    fun `the screen pulse starts with the ringtone and stops when the ring session ends`() {
        val screen = FakeLight()
        val session = SeniorRingSession(all.copy(pulseScreen = true), scheduler, { now }, audio, memory, speaker, light, haptics, screen)
        audio.dnd = true
        session.start()

        scheduler.advance(2_000)
        assertFalse("do not disturb is holding the call back", screen.on)
        audio.playing = true
        scheduler.advance(500)
        assertTrue(screen.on)
        audio.playing = false
        scheduler.advance(500)
        assertTrue("a silence leaves it on, as it leaves the flash", screen.on)

        session.end()
        assertFalse(screen.on)
        assertEquals(1, screen.starts)
    }

    @Test
    fun `the screen pulse stays off when its switch is off`() {
        val screen = FakeLight()
        val session = SeniorRingSession(all, scheduler, { now }, audio, memory, speaker, light, haptics, screen)
        session.start()
        audio.playing = true

        scheduler.advance(5_000)
        session.end()

        assertEquals(0, screen.starts)
    }

    private val screenLight = FakeLight()
    private val night = all.copy(pulseScreen = true, softerAtNight = true, nightCapPercent = 40)

    private fun nightSession() = SeniorRingSession(night, scheduler, { now }, audio, memory, speaker, light, haptics, screenLight, askNight = true)

    /** #53: 40 percent of 15 steps is 6. */
    @Test
    fun `a loud ring that has to stay soft comes down and goes back after`() {
        audio.volume = 12
        val session = nightSession()
        session.start()
        session.announce("Call from Daughter")
        audio.playing = true
        scheduler.advance(1_000)

        session.settleNight(soft = true)
        assertEquals(6, audio.volume)
        scheduler.advance(30_000)

        assertEquals("no climb after it came down", listOf(6), audio.writes)
        assertEquals("the name is still spoken, and again later", setOf("Call from Daughter"), speaker.said.toSet())
        assertTrue("the vibration stays", haptics.on)
        assertEquals("no flash", 0, light.starts)
        assertEquals("no screen pulse", 0, screenLight.starts)

        session.end()
        assertEquals(12, audio.volume)
        assertNull(memory.saved)
    }

    @Test
    fun `a quiet ring that has to stay soft climbs a step at a time to the cap`() {
        audio.volume = 2
        val session = nightSession()
        session.start()
        audio.playing = true
        session.settleNight(soft = true)
        assertEquals("under the cap already", emptyList<Int>(), audio.writes)

        scheduler.advance(40_000)
        assertEquals(listOf(3, 4, 5, 6), audio.writes)
        assertEquals(2 to 6, memory.saved)

        session.end()
        assertEquals(2, audio.volume)
    }

    @Test
    fun `a muted ring stays muted at night`() {
        audio.volume = 0
        val session = nightSession()
        session.start()
        session.settleNight(soft = true)
        scheduler.advance(30_000)
        session.end()

        assertEquals(emptyList<Int>(), audio.writes)
    }

    @Test
    fun `until it's known who calls at night nothing speaks, flashes or climbs`() {
        val session = nightSession()
        session.start()
        session.announce("Call from Daughter")
        audio.playing = true

        scheduler.advance(15_000)
        assertTrue(session.askingNight)
        assertEquals(emptyList<Int>(), audio.writes)
        assertEquals(emptyList<String>(), speaker.said)
        assertEquals(0, light.starts)
        assertEquals(0, screenLight.starts)

        session.settleNight(soft = false)
        session.settleNight(soft = true)
        scheduler.advance(10_000)
        assertFalse(session.askingNight)
        assertEquals("as loud as by day, and the first answer stands", 15, audio.volume)
        assertEquals(listOf("Call from Daughter"), speaker.said)
        assertTrue(light.on)
        assertTrue(screenLight.on)
    }

    @Test
    fun `a night call silenced before the answer keeps its volume`() {
        audio.volume = 12
        val session = nightSession()
        session.start()
        audio.playing = true
        scheduler.advance(1_000)
        audio.playing = false
        scheduler.advance(500)

        session.settleNight(soft = true)
        scheduler.advance(20_000)

        assertTrue(session.isSilenced)
        assertEquals(emptyList<Int>(), audio.writes)
        assertEquals("it was never put on for this call", 0, light.starts)
    }

    @Test
    fun `a ring turned down at night goes back up after its process died`() {
        audio.volume = 12
        val session = nightSession()
        session.start()
        audio.playing = true
        session.settleNight(soft = true)

        // The next broadcast's process finds what this one wrote down.
        SeniorRingSession.restore(audio, memory)

        assertEquals(12, audio.volume)
        assertNull(memory.saved)
    }
}
