package com.sysadmindoc.callshield.service.senior

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.util.Log
import com.sysadmindoc.callshield.data.SoundShape
import com.sysadmindoc.callshield.data.SoundTuning

/**
 * An audio session of a sound's own, with the loudness boost and the sound
 * shape on it (#67, #53). The boost lifts it over the ringtone it plays along
 * with, which no volume can do: both are on the ring stream. Its limiter keeps
 * the lift from clipping. [release] it with the sound that uses it.
 */
internal class TunedSession private constructor(
    val id: Int,
    val loudness: LoudnessEnhancer?,
    val equalizer: Equalizer?,
) {
    fun release() {
        listOfNotNull(loudness, equalizer).forEach { effect ->
            try {
                effect.release()
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't release a sound effect", e)
            }
        }
    }

    companion object {
        private const val TAG = "TunedSession"
        private const val MILLIHERTZ = 1_000

        /**
         * Null when [tuning] needs no effect, or this phone made none of the
         * ones it needs: the sound then plays on its player's own session, as
         * recorded.
         */
        fun open(
            context: Context,
            tuning: SoundTuning,
        ): TunedSession? {
            if (!tuning.needsEffect) return null
            val id =
                try {
                    context.getSystemService(AudioManager::class.java)?.generateAudioSessionId() ?: AudioManager.ERROR
                } catch (e: RuntimeException) {
                    Log.w(TAG, "No audio session of its own for the sound", e)
                    AudioManager.ERROR
                }
            if (id <= 0) return null
            val loudness = if (tuning.boostMb > 0) started({ LoudnessEnhancer(id) }) { setTargetGain(tuning.boostMb) } else null
            val equalizer = if (tuning.shape != SoundShape.AS_RECORDED) started({ Equalizer(0, id) }) { setShape(tuning.shape) } else null
            return if (loudness == null && equalizer == null) null else TunedSession(id, loudness, equalizer)
        }

        private fun Equalizer.setShape(shape: SoundShape) {
            val range = bandLevelRange
            val centers = List(numberOfBands.toInt()) { getCenterFreq(it.toShort()) / MILLIHERTZ }
            shape.bandLevels(centers, range.first().toInt(), range.last().toInt()).forEachIndexed { band, level ->
                setBandLevel(band.toShort(), level.toShort())
            }
        }

        /** The effect [make] gives, set and turned on; null when this phone can't. */
        private fun <T : AudioEffect> started(
            make: () -> T,
            set: T.() -> Unit,
        ): T? {
            var made: T? = null
            return try {
                val effect = make()
                made = effect
                effect.set()
                if (effect.setEnabled(true) == AudioEffect.SUCCESS) {
                    effect
                } else {
                    effect.release()
                    null
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "A sound plays without one of its effects", e)
                made?.release()
                null
            }
        }
    }
}
