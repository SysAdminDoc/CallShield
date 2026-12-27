package com.sysadmindoc.callshield.service.senior

import android.content.Context
import android.media.AudioManager
import android.telephony.TelephonyManager
import android.util.Log

/**
 * Keeps the in-call volume from staying under a level while a phone call is
 * on (#60), for someone whose cheek or hand presses the side key down mid-call
 * and who can't find the way back up. It looks once a second and puts the
 * volume back; the keys themselves are never intercepted, so a press still
 * moves the volume for that second. It stops by itself once the call ends.
 * Main thread only.
 */
internal class CallVolumeFloor(
    private val scheduler: SeniorRingSession.Scheduler,
    private val audio: Audio,
    private val percent: Int,
    private val onStopped: () -> Unit = {},
) {
    internal interface Audio {
        fun inCall(): Boolean

        fun volumeFixed(): Boolean

        fun volume(): Int

        fun maxVolume(): Int

        fun setVolume(index: Int)
    }

    private var stopped = false

    val isStopped: Boolean get() = stopped

    fun start() = hold()

    fun stop() {
        if (stopped) return
        stopped = true
        scheduler.cancelAll()
        onStopped()
    }

    private fun hold() {
        if (stopped) return
        try {
            if (!audio.inCall() || audio.volumeFixed()) {
                stop()
                return
            }
            val floor = RingerFloor.floorIndex(audio.maxVolume(), percent)
            if (audio.volume() < floor) audio.setVolume(floor)
        } catch (e: RuntimeException) {
            // A refusal (SecurityException) or a phone service that went away mid-call.
            Log.w(TAG, "Couldn't keep the call volume", e)
            stop()
            return
        }
        scheduler.postDelayed(CHECK_MS) { hold() }
    }

    companion object {
        private const val TAG = "CallVolumeFloor"
        const val CHECK_MS = 1_000L
    }
}

internal class SystemCallAudio(
    context: Context,
) : CallVolumeFloor.Audio {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val telephony = context.getSystemService(TelephonyManager::class.java)

    /** Telecom's own state across every SIM; a second call ringing in still counts as the call. */
    @Suppress("DEPRECATION")
    override fun inCall(): Boolean = telephony?.callState.let { it != null && it != TelephonyManager.CALL_STATE_IDLE }

    override fun volumeFixed(): Boolean = audioManager.isVolumeFixed

    override fun volume(): Int = audioManager.getStreamVolume(AudioManager.STREAM_VOICE_CALL)

    override fun maxVolume(): Int = audioManager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)

    override fun setVolume(index: Int) = audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, index, 0)
}
