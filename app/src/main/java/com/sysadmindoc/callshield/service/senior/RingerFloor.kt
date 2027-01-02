package com.sysadmindoc.callshield.service.senior

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.util.Log
import kotlin.math.ceil
import kotlin.math.floor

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
 *
 * With "Softer at night" (#53) on, the floor never goes above the night's cap,
 * and a call that has to stay soft leaves a muted ringer muted.
 *
 * Android 17 ignores a volume change from an app with nothing on screen and no
 * foreground service, without telling it, so each change is read back and one
 * that didn't take is [Outcome.REFUSED], never RAISED.
 *
 * What the volume was before the first raise is written down, so turning the
 * floor off can put it back ([release]). Vibrate and Silent aren't put back:
 * weeks later that would mute a phone whose owner has got used to hearing it.
 */
internal object RingerFloor {
    private const val TAG = "RingerFloor"
    private const val PERCENT = 100.0
    val STREAMS = listOf(AudioManager.STREAM_RING, AudioManager.STREAM_NOTIFICATION)

    enum class Outcome { RAISED, ALREADY_AUDIBLE, DO_NOT_DISTURB, SILENT_NEEDS_ACCESS, FIXED_VOLUME, LEFT_MUTED, REFUSED }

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

    /** A stream's volume before the floor first raised it, and the level the floor last gave it. */
    data class Raise(
        val from: Int,
        val to: Int,
    )

    interface Memory {
        fun load(stream: Int): Raise?

        fun save(
            stream: Int,
            raise: Raise,
        )

        fun clear()

        /** Whether Android turned down the floor's last change, which Senior care's card says. */
        var refused: Boolean
    }

    /** The lowest volume step at or above [percent] of [max]; never 0 while the stream has steps. */
    fun floorIndex(
        max: Int,
        percent: Int,
    ): Int = if (max <= 0) 0 else ceil(max * percent / PERCENT).toInt().coerceIn(1, max)

    /** The highest volume step at or below [percent] of [max]; never 0 while the stream has steps, since that mutes it. */
    fun capIndex(
        max: Int,
        percent: Int,
    ): Int = if (max <= 0) 0 else floor(max * percent / PERCENT).toInt().coerceIn(1, max)

    fun apply(
        audio: Audio,
        percent: Int,
        capPercent: Int? = null,
        unmute: Boolean = true,
        memory: Memory? = null,
    ): Outcome {
        if (audio.volumeFixed) return Outcome.FIXED_VOLUME
        if (audio.doNotDisturb) return Outcome.DO_NOT_DISTURB
        if (!unmute && audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) return Outcome.LEFT_MUTED
        if (audio.ringerMode == AudioManager.RINGER_MODE_SILENT && !audio.policyAccess) return Outcome.SILENT_NEEDS_ACCESS
        val muted = audio.ringerMode != AudioManager.RINGER_MODE_NORMAL
        return try {
            var raised = false
            var refused = false
            if (muted) {
                // Back to Normal first, which brings back the volume the ring had,
                // so a floor below it doesn't pull a loud ringer down.
                audio.setRingerModeNormal()
                if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) return Outcome.REFUSED
                raised = true
            }
            STREAMS.forEach { stream ->
                val max = audio.maxVolume(stream)
                val lowest = floorIndex(max, percent)
                val target = if (capPercent == null) lowest else minOf(lowest, capIndex(max, capPercent))
                val level = audio.volume(stream)
                if (level < target && (unmute || level > 0)) {
                    audio.setVolume(stream, target)
                    if (audio.volume(stream) > level) {
                        memory?.save(stream, Raise(memory.load(stream)?.from ?: level, target))
                        raised = true
                    } else {
                        refused = true
                    }
                }
            }
            when {
                refused -> Outcome.REFUSED
                raised -> Outcome.RAISED
                else -> Outcome.ALREADY_AUDIBLE
            }
        } catch (e: SecurityException) {
            // On a muted phone the grant was taken back, or this phone guards more than AOSP does.
            Log.w(TAG, "Android refused the ringer change", e)
            if (audio.ringerMode == AudioManager.RINGER_MODE_SILENT) Outcome.SILENT_NEEDS_ACCESS else Outcome.REFUSED
        } catch (e: RuntimeException) {
            // Android 17's refusal, which its test switch throws.
            Log.w(TAG, "Android refused the ringer change", e)
            Outcome.REFUSED
        }
    }

    fun apply(
        context: Context,
        percent: Int,
        capPercent: Int? = null,
        unmute: Boolean = true,
    ): Outcome =
        try {
            val memory = PrefsFloorMemory(context)
            apply(SystemAudio(context), percent, capPercent, unmute, memory).also { memory.refused = it == Outcome.REFUSED }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't check the ringer", e)
            Outcome.ALREADY_AUDIBLE
        }

    /**
     * The floor is off: a stream still at the level it gave goes back to where
     * it was. One the person has moved since stays where they put it. A muted
     * ringer hides the level and Do Not Disturb guards it, so then nothing is
     * decided or forgotten until a later try.
     */
    fun release(
        audio: Audio,
        memory: Memory,
    ) {
        if (STREAMS.all { memory.load(it) == null }) return
        if (audio.doNotDisturb || audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        try {
            STREAMS.forEach { stream ->
                val raise = memory.load(stream) ?: return@forEach
                if (audio.volume(stream) == raise.to) audio.setVolume(stream, raise.from)
            }
        } finally {
            memory.clear()
        }
    }

    fun release(context: Context) {
        try {
            release(SystemAudio(context), PrefsFloorMemory(context))
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't put the volume back", e)
        }
    }

    /** Whether Android turned down the last change, so the ringer may sit under the floor until the next ring. */
    fun lastChangeRefused(context: Context): Boolean = PrefsFloorMemory(context).refused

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
