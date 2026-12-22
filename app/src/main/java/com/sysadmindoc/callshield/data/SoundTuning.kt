package com.sysadmindoc.callshield.data

import androidx.annotation.StringRes
import com.sysadmindoc.callshield.R
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

/** Which pitches of CallShield's own sounds come out stronger or weaker (#53). The settings store the [id]. */
enum class SoundShape(
    val id: String,
    @param:StringRes val label: Int,
) {
    AS_RECORDED("recorded", R.string.settings_senior_sound_shape_recorded),

    /** Lifts 1 to 3 kHz, where consonants are. */
    CLEARER_SPEECH("speech", R.string.settings_senior_sound_shape_speech),

    /** Lifts 500 Hz to 2 kHz and cuts the top, which walls and doors take away anyway. */
    THROUGH_WALLS("walls", R.string.settings_senior_sound_shape_walls),

    /** Cuts above 4 kHz, for ears that find high notes harsh. */
    SOFTER_HIGHS("soft_highs", R.string.settings_senior_sound_shape_soft),
    ;

    /**
     * What each of a phone's equalizer bands is set to, in hundredths of a dB.
     * Phones differ in how many bands they have and where those sit, so each
     * one takes the curve's value at its own center, inside [minMb]..[maxMb].
     */
    fun bandLevels(
        centersHz: List<Int>,
        minMb: Int,
        maxMb: Int,
    ): List<Int> = centersHz.map { hz -> levelAt(hz.coerceAtLeast(1).toDouble()).roundToInt().coerceIn(minMb, maxMb) }

    private fun levelAt(hz: Double): Double =
        when (this) {
            AS_RECORDED -> 0.0
            CLEARER_SPEECH -> SPEECH_LIFT_MB * within(hz, SPEECH_FROM_HZ, SPEECH_TO_HZ)
            THROUGH_WALLS -> WALLS_LIFT_MB * within(hz, WALLS_FROM_HZ, WALLS_TO_HZ) - CUT_MB * above(hz)
            SOFTER_HIGHS -> -CUT_MB * above(hz)
        }

    /** 1 from [low] to [high], down to 0 an octave outside. */
    private fun within(
        hz: Double,
        low: Double,
        high: Double,
    ): Double {
        val octavesOut = if (hz in low..high) 0.0 else minOf(abs(log2(hz / low)), abs(log2(hz / high)))
        return (1 - octavesOut).coerceAtLeast(0.0)
    }

    /** Half at [CUT_HZ], none half an octave below it and all of it half an octave above. */
    private fun above(hz: Double): Double = (HALF + log2(hz / CUT_HZ)).coerceIn(0.0, 1.0)

    companion object {
        private const val SPEECH_LIFT_MB = 700
        private const val SPEECH_FROM_HZ = 1_000.0
        private const val SPEECH_TO_HZ = 3_000.0
        private const val WALLS_LIFT_MB = 600
        private const val WALLS_FROM_HZ = 500.0
        private const val WALLS_TO_HZ = 2_000.0
        private const val CUT_MB = 900
        private const val CUT_HZ = 4_000.0
        private const val HALF = 0.5

        fun of(id: String?): SoundShape = entries.firstOrNull { it.id == id } ?: AS_RECORDED
    }
}

/**
 * How CallShield's own sounds play (#53): the spoken name, the attention sound,
 * a person's ring sound and the reminder chime. The ring volume still counts
 * on top, and the phone's ringtone keeps its own level.
 */
data class SoundTuning(
    val gainDb: Int = DEFAULT_GAIN_DB,
    val shape: SoundShape = SoundShape.AS_RECORDED,
) {
    /** What the loudness effect adds, in hundredths of a dB. */
    val boostMb: Int get() = gainDb.coerceAtLeast(0) * MB_PER_DB

    /** What a player's own volume is scaled to: all of it from 0 dB up, less below. */
    val volume: Float get() = if (gainDb >= 0) 1f else 10.0.pow(gainDb / DB_PER_TENFOLD).toFloat()

    /** Whether the sound needs an audio session of its own with an effect on it. */
    val needsEffect: Boolean get() = boostMb > 0 || shape != SoundShape.AS_RECORDED

    /**
     * The same for the reminder chime, which never had the boost the rest has:
     * it moves by as many dB as they do, from where it has always been.
     */
    val chime: SoundTuning get() = copy(gainDb = gainDb - DEFAULT_GAIN_DB)

    companion object {
        /** About twice as loud to the ear, and what speech has had since #67. */
        const val DEFAULT_GAIN_DB = 10
        const val MIN_GAIN_DB = -15
        const val MAX_GAIN_DB = 15
        private const val MB_PER_DB = 100
        private const val DB_PER_TENFOLD = 20.0
    }
}
