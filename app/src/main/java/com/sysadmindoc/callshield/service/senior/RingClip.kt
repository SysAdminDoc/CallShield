package com.sysadmindoc.callshield.service.senior

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.audiofx.LoudnessEnhancer
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.io.IOException

/**
 * A trusted person's own ring sound (#60), played where the spoken name would
 * go. It uses the speech's stream and loudness boost, so it follows the ring
 * volume and its escalation, goes quiet on Silent, Vibrate and Do Not Disturb,
 * and the speech content type keeps it apart from Telecom's ringtone in
 * [SystemRingAudio.ringtonePlaying]. Each play stops after [MAX_PLAY_MS], so a
 * long song can't run on past the ring. Main thread only.
 */
internal class RingClip(
    context: Context,
    private val file: File,
    private val attributes: AudioAttributes = SeniorAudioAttributes.speech,
) : SeniorRingSession.ClipPlayer {
    private val main = Handler(Looper.getMainLooper())
    private val boost: Pair<Int, LoudnessEnhancer>? = TtsSpeaker.boostedSession(context)
    private val cap = Runnable { finish(true) }
    private var player: MediaPlayer? = null
    private var onDone: ((Boolean) -> Unit)? = null
    private var released = false

    override fun play(onDone: (Boolean) -> Unit) {
        if (released) {
            main.post { onDone(false) }
            return
        }
        finish(true)
        this.onDone = onDone
        val started = start()
        if (started == null) {
            finish(false)
            return
        }
        player = started
        main.postDelayed(cap, MAX_PLAY_MS)
    }

    override fun stop() = finish(true)

    override fun release() {
        if (released) return
        finish(true)
        released = true
        try {
            boost?.second?.release()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't release the ring sound's boost", e)
        }
    }

    private fun start(): MediaPlayer? {
        val media = MediaPlayer()
        return try {
            media.setAudioAttributes(attributes)
            boost?.let { (session, _) -> media.audioSessionId = session }
            media.setDataSource(file.path)
            media.setOnCompletionListener { finish(true) }
            media.setOnErrorListener { _, _, _ ->
                finish(false)
                true
            }
            // A local file in the app's own storage, so preparing it here is quick.
            media.prepare()
            media.start()
            media
        } catch (e: IOException) {
            Log.w(TAG, "The ring sound won't play", e)
            media.release()
            null
        } catch (e: RuntimeException) {
            Log.w(TAG, "The ring sound won't play", e)
            media.release()
            null
        }
    }

    private fun finish(played: Boolean) {
        main.removeCallbacks(cap)
        player?.let { media ->
            player = null
            try {
                media.stop()
            } catch (e: IllegalStateException) {
                Log.w(TAG, "The ring sound had already stopped", e)
            }
            media.release()
        }
        val callback = onDone ?: return
        onDone = null
        main.post { callback(played) }
    }

    companion object {
        private const val TAG = "RingClip"

        /** The longest one play lasts; the session plays it again after its usual gap. */
        const val MAX_PLAY_MS = 12_000L
    }
}
