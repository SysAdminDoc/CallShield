package com.sysadmindoc.callshield.service.senior

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import com.sysadmindoc.callshield.data.VibrationPattern

/**
 * A heavier, rhythmic vibration for a ringing call and for missed-call
 * reminders, in the rhythm picked in Settings (#53).
 *
 * What Android does with it (VibratorManagerService and VibrationSettings):
 * - A background app may only vibrate with a few usages, among them ringtone,
 *   alarm and notification. The ring uses USAGE_RINGTONE and the reminder
 *   USAGE_NOTIFICATION, which keeps both inside the user's own settings.
 * - Ringtone and notification vibrations are dropped while the ringer is on
 *   Silent, and they follow the "Ring vibration" and "Notification vibration"
 *   strengths in Settings, so turning those off turns this off too.
 * - A newer vibration of the same importance replaces the one playing. The
 *   ring pattern therefore starts after Telecom's own ring vibration (see
 *   [SeniorRingSession.HAPTICS_DELAY_MS]) and plays in its place. Telecom's
 *   cancel on a volume-key silence only cancels Telecom's own vibration, so
 *   this one keeps going until the call is answered or ends.
 * - Phones without amplitude control play every pulse at their one strength.
 */
internal class StrongVibration(
    context: Context,
    private val pattern: VibrationPattern = VibrationPattern.LONG_PULSES,
) : SeniorRingSession.Haptics {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }

    override fun startRing() = play(ring(pattern), RING_REPEAT_FROM, ringtone = true)

    fun pulse() = play(reminder(pattern), NO_REPEAT, ringtone = false)

    /** One turn of the ring's rhythm, for "Try it". False on Silent, where Android would drop it. */
    fun tryOnce(): Boolean {
        if (audio?.ringerMode == AudioManager.RINGER_MODE_SILENT) return false
        play(ring(pattern), NO_REPEAT, ringtone = true)
        return true
    }

    override fun stop() {
        try {
            vibrator?.cancel()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't stop the vibration", e)
        }
    }

    private fun play(
        timings: LongArray,
        repeatFrom: Int,
        ringtone: Boolean,
    ) {
        val vibrator = vibrator?.takeIf { it.hasVibrator() } ?: return
        try {
            val effect = VibrationEffect.createWaveform(timings, amplitudes(timings), repeatFrom)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val usage = if (ringtone) VibrationAttributes.USAGE_RINGTONE else VibrationAttributes.USAGE_NOTIFICATION
                vibrator.vibrate(effect, VibrationAttributes.createForUsage(usage))
            } else {
                val usage = if (ringtone) AudioAttributes.USAGE_NOTIFICATION_RINGTONE else AudioAttributes.USAGE_NOTIFICATION
                @Suppress("DEPRECATION")
                vibrator.vibrate(effect, AudioAttributes.Builder().setUsage(usage).build())
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't vibrate", e)
        }
    }

    companion object {
        private const val TAG = "StrongVibration"
        private const val FULL = 255

        private const val NO_REPEAT = -1

        /** The ring starts over at its first pulse, so no repeat opens on a dead beat. */
        const val RING_REPEAT_FROM = 1

        // Each rhythm is times in milliseconds, rest and pulse by turns, starting with a rest of 0.

        // Two long pulses and a longer one, then a short rest: on for 70% of each
        // cycle, where AOSP's default ring vibration is on for half.
        private val LONG_RING = longArrayOf(0, 800, 300, 800, 300, 1_200, 600)
        private val LONG_REMINDER = longArrayOf(0, 500, 250, 500, 250, 700)

        // Four sharp taps and a rest, which feels like someone tapping you on the shoulder.
        private val QUICK_RING = longArrayOf(0, 70, 80, 70, 80, 70, 80, 70, 600)
        private val QUICK_REMINDER = longArrayOf(0, 70, 80, 70, 80, 70, 80, 70, 400, 70, 80, 70, 80, 70, 80, 70)

        // Three short, three long, three short.
        private val SOS_RING =
            longArrayOf(0, 200, 150, 200, 150, 200, 350, 600, 200, 600, 200, 600, 350, 200, 150, 200, 150, 200, 1_200)
        private val SOS_REMINDER =
            longArrayOf(0, 120, 90, 120, 90, 120, 210, 360, 120, 360, 120, 360, 210, 120, 90, 120, 90, 120)

        /** One cycle of the ring's rhythm, which repeats from [RING_REPEAT_FROM] until the call is answered or ends. */
        fun ring(pattern: VibrationPattern): LongArray =
            when (pattern) {
                VibrationPattern.LONG_PULSES -> LONG_RING
                VibrationPattern.QUICK_TAPS -> QUICK_RING
                VibrationPattern.SOS -> SOS_RING
            }

        /** The short form a missed-call reminder plays once. */
        fun reminder(pattern: VibrationPattern): LongArray =
            when (pattern) {
                VibrationPattern.LONG_PULSES -> LONG_REMINDER
                VibrationPattern.QUICK_TAPS -> QUICK_REMINDER
                VibrationPattern.SOS -> SOS_REMINDER
            }

        /** Every pulse at full strength, every rest at none. */
        fun amplitudes(timings: LongArray): IntArray = IntArray(timings.size) { if (it % 2 == 1) FULL else 0 }
    }
}
