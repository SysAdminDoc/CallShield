package com.sysadmindoc.callshield.service.senior

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.util.Log
import kotlin.math.ceil

/**
 * Keeps the ring and notification volumes from sitting below a floor, so a
 * volume pushed down by accident doesn't cost someone their calls.
 *
 * It's honest about Android's quiet modes, which AudioService enforces anyway:
 * - Do Not Disturb is never touched. The user (or a schedule) chose it, and
 *   changing it needs a grant this aid doesn't use for that.
 * - Vibrate: leaving it for Normal needs no grant (AudioService only guards a
 *   change into or out of Silent, which can toggle zen mode).
 * - Silent: AudioService refuses with "Not allowed to change Do Not Disturb
 *   state" unless the app holds notification policy access. Without it the
 *   floor waits, and Settings offers the grant.
 */
internal object RingerFloor {
    private const val TAG = "RingerFloor"
    private const val PERCENT = 100.0
    val STREAMS = listOf(AudioManager.STREAM_RING, AudioManager.STREAM_NOTIFICATION)

    enum class Outcome { RAISED, ALREADY_AUDIBLE, DO_NOT_DISTURB, SILENT_NEEDS_ACCESS, FIXED_VOLUME }

    interface Audio {
        val ringerMode: Int
        val doNotDisturb: Boolean
        val policyAccess: Boolean
        val volumeFixed: Boolean

        fun volume(stream: Int): Int

        fun maxVolume(stream: Int): Int

        fun setVolume(
            stream: Int,
            index: Int,
        )

        fun setRingerModeNormal()
    }

    /** The lowest volume step at or above [percent] of [max]; never 0 while the stream has steps. */
    fun floorIndex(
        max: Int,
        percent: Int,
    ): Int = if (max <= 0) 0 else ceil(max * percent / PERCENT).toInt().coerceIn(1, max)

    fun apply(
        audio: Audio,
        percent: Int,
    ): Outcome {
        if (audio.volumeFixed) return Outcome.FIXED_VOLUME
        if (audio.doNotDisturb) return Outcome.DO_NOT_DISTURB
        return try {
            var raised = false
            when (audio.ringerMode) {
                AudioManager.RINGER_MODE_SILENT -> {
                    if (!audio.policyAccess) return Outcome.SILENT_NEEDS_ACCESS
                    audio.setRingerModeNormal()
                    raised = true
                }

                AudioManager.RINGER_MODE_VIBRATE -> {
                    // Back to Normal first, which brings back the volume the ring had,
                    // so a floor below it doesn't pull a loud ringer down.
                    audio.setRingerModeNormal()
                    raised = true
                }
            }
            STREAMS.forEach { stream ->
                val target = floorIndex(audio.maxVolume(stream), percent)
                if (audio.volume(stream) < target) {
                    audio.setVolume(stream, target)
                    raised = true
                }
            }
            if (raised) Outcome.RAISED else Outcome.ALREADY_AUDIBLE
        } catch (_: SecurityException) {
            // Android refused: the grant was taken back, or this phone guards more than AOSP does.
            Outcome.SILENT_NEEDS_ACCESS
        }
    }

    fun apply(
        context: Context,
        percent: Int,
    ): Outcome =
        try {
            apply(SystemAudio(context), percent)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't check the ringer", e)
            Outcome.ALREADY_AUDIBLE
        }

    /** Whether Do Not Disturb holds anything back now. */
    fun doNotDisturbOn(notificationManager: NotificationManager?): Boolean {
        val filter = notificationManager?.currentInterruptionFilter ?: return false
        return filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }

    private class SystemAudio(
        context: Context,
    ) : Audio {
        private val audioManager = context.getSystemService(AudioManager::class.java)
        private val notificationManager = context.getSystemService(NotificationManager::class.java)

        override val ringerMode: Int get() = audioManager.ringerMode
        override val doNotDisturb: Boolean get() = doNotDisturbOn(notificationManager)
        override val policyAccess: Boolean get() = notificationManager?.isNotificationPolicyAccessGranted == true
        override val volumeFixed: Boolean get() = audioManager.isVolumeFixed

        override fun volume(stream: Int): Int = audioManager.getStreamVolume(stream)

        override fun maxVolume(stream: Int): Int = audioManager.getStreamMaxVolume(stream)

        override fun setVolume(
            stream: Int,
            index: Int,
        ) = audioManager.setStreamVolume(stream, index, 0)

        override fun setRingerModeNormal() {
            audioManager.ringerMode = AudioManager.RINGER_MODE_NORMAL
        }
    }
}
