package com.sysadmindoc.callshield.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #53: how loud CallShield's own sounds play, and their shape on whatever equalizer a phone has. */
class SoundTuningTest {
    @Test
    fun `an untouched setting keeps the boost speech always had, and none on the chime`() {
        val tuning = SeniorCareSettings().soundTuning

        assertEquals(1_000, tuning.boostMb)
        assertEquals(1f, tuning.volume, 0f)
        assertEquals(SoundShape.AS_RECORDED, tuning.shape)
        assertEquals(0, tuning.chime.boostMb)
        assertEquals(1f, tuning.chime.volume, 0f)
        assertFalse("the chime plays the way it always has", tuning.chime.needsEffect)
    }

    @Test
    fun `above zero it boosts, below zero it turns the player down`() {
        assertEquals(1_500, SoundTuning(15).boostMb)
        assertEquals(1f, SoundTuning(15).volume, 0f)

        assertFalse(SoundTuning(0).needsEffect)
        assertEquals(1f, SoundTuning(0).volume, 0f)

        assertEquals(0, SoundTuning(-6).boostMb)
        assertEquals("6 dB down is about half", 0.501f, SoundTuning(-6).volume, 0.001f)
        assertEquals(0.178f, SoundTuning(-15).volume, 0.001f)
        assertFalse("a quieter sound needs no effect", SoundTuning(-6).needsEffect)
        assertTrue("a shaped one does", SoundTuning(-6, SoundShape.SOFTER_HIGHS).needsEffect)
    }

    @Test
    fun `the chime moves by as much as the rest`() {
        assertEquals(500, SoundTuning(15).chime.boostMb)
        assertEquals("10 dB down", 0.316f, SoundTuning(0).chime.volume, 0.001f)
        assertEquals(SoundShape.THROUGH_WALLS, SoundTuning(0, SoundShape.THROUGH_WALLS).chime.shape)
    }

    @Test
    fun `the shapes on a phone with five bands`() {
        assertEquals(listOf(0, 0, 0, 0, 0), SoundShape.AS_RECORDED.on(FIVE))
        assertEquals("1 to 3 kHz up", listOf(0, 0, 605, 516, 0), SoundShape.CLEARER_SPEECH.on(FIVE))
        assertEquals("the middle up, the top down", listOf(0, 0, 600, -222, -900), SoundShape.THROUGH_WALLS.on(FIVE))
        assertEquals("only the top down", listOf(0, 0, 0, -313, -900), SoundShape.SOFTER_HIGHS.on(FIVE))
    }

    @Test
    fun `the shapes on a phone with ten bands`() {
        assertEquals(List(10) { 0 }, SoundShape.AS_RECORDED.on(TEN))
        assertEquals(listOf(0, 0, 0, 0, 0, 700, 700, 409, 0, 0), SoundShape.CLEARER_SPEECH.on(TEN))
        assertEquals(listOf(0, 0, 0, 0, 600, 600, 600, -450, -900, -900), SoundShape.THROUGH_WALLS.on(TEN))
        assertEquals(listOf(0, 0, 0, 0, 0, 0, 0, -450, -900, -900), SoundShape.SOFTER_HIGHS.on(TEN))
    }

    @Test
    fun `no band goes past what the phone allows`() {
        assertEquals(listOf(0, 0, 500, 500, 0), SoundShape.CLEARER_SPEECH.bandLevels(FIVE, -500, 500))
        assertEquals(listOf(0, 0, 0, -313, -500), SoundShape.SOFTER_HIGHS.bandLevels(FIVE, -500, 500))
        assertEquals("an equalizer with no bands", emptyList<Int>(), SoundShape.SOFTER_HIGHS.bandLevels(emptyList(), -500, 500))
    }

    @Test
    fun `an unknown shape plays as recorded, and a gain out of range is pulled in`() {
        assertEquals(SoundShape.AS_RECORDED, SoundShape.of("bass"))
        assertEquals(15, SeniorCareSettings(soundGainDb = 60).sanitized().soundGainDb)
        assertEquals(-15, SeniorCareSettings(soundGainDb = -60).sanitized().soundGainDb)
    }

    private fun SoundShape.on(centersHz: List<Int>) = bandLevels(centersHz, -1_500, 1_500)

    private companion object {
        /** Where AOSP's own equalizer has its five bands, and the usual ten. */
        val FIVE = listOf(60, 230, 910, 3_600, 14_000)
        val TEN = listOf(31, 62, 125, 250, 500, 1_000, 2_000, 4_000, 8_000, 16_000)
    }
}
