package com.sysadmindoc.callshield.service.senior

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log

/**
 * A heavier, rhythmic vibration for a ringing call and for missed-call
 * reminders.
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
) : SeniorRingSession.Haptics {
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }

    override fun startRing() = play(VibrationEffect.createWaveform(RING_TIMINGS, RING_AMPLITUDES, RING_REPEAT_FROM), ringtone = true)

    fun pulse() = play(VibrationEffect.createWaveform(REMINDER_TIMINGS, REMINDER_AMPLITUDES, -1), ringtone = false)

    override fun stop() {
        try {
            vibrator?.cancel()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't stop the vibration", e)
        }
    }

    private fun play(
        effect: VibrationEffect,
        ringtone: Boolean,
    ) {
        val vibrator = vibrator?.takeIf { it.hasVibrator() } ?: return
        try {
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

        // Two long pulses and a longer one, then a short rest, at full strength:
        // on for 70% of each cycle, where AOSP's default ring vibration is on for half.
        val RING_TIMINGS = longArrayOf(0, 800, 300, 800, 300, 1_200, 600)
        val RING_AMPLITUDES = intArrayOf(0, FULL, 0, FULL, 0, FULL, 0)
        const val RING_REPEAT_FROM = 1

        // Three firm taps.
        val REMINDER_TIMINGS = longArrayOf(0, 500, 250, 500, 250, 700)
        val REMINDER_AMPLITUDES = intArrayOf(0, FULL, 0, FULL, 0, FULL)

        /** The share of one repeat of the ring pattern spent vibrating. */
        fun ringDutyCycle(): Double {
            val cycle = RING_TIMINGS.drop(RING_REPEAT_FROM)
            val amplitudes = RING_AMPLITUDES.drop(RING_REPEAT_FROM)
            val on = cycle.zip(amplitudes).filter { it.second > 0 }.sumOf { it.first }
            return on.toDouble() / cycle.sum()
        }
    }
}
