package com.sysadmindoc.callshield.service.senior

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RawRes
import com.sysadmindoc.callshield.data.SoundTuning
import java.io.File
import java.io.IOException

/** Where a [RingClip]'s sound comes from. */
internal sealed interface SoundSource {
    /** A file in the app's own storage. */
    data class Stored(
        val file: File,
    ) : SoundSource

    /** A sound that came with the app. */
    data class BuiltIn(
        @param:RawRes val sound: Int,
    ) : SoundSource

    /** A sound Android keeps: the reminder's chime is the phone's own notification sound. */
    data class Content(
        val uri: Uri,
    ) : SoundSource
}

/**
 * A trusted person's own ring sound (#60) or an attention sound (#53), played
 * where the spoken name would go. It uses the speech's stream and its
 * [tuning], so it follows the ring volume and its escalation, goes quiet on
 * Silent, Vibrate and Do Not Disturb, and the speech content type keeps it
 * apart from Telecom's ringtone in [SystemRingAudio.ringtonePlaying]. Each play
 * stops after [maxPlayMs], so a long song can't run on past the ring. Main
 * thread only.
 */
internal class RingClip(
    private val context: Context,
    private val source: SoundSource,
    private val tuning: SoundTuning = SoundTuning(),
    private val attributes: AudioAttributes = SeniorAudioAttributes.speech,
    private val maxPlayMs: Long = MAX_PLAY_MS,
) : SeniorRingSession.ClipPlayer {
    private val main = Handler(Looper.getMainLooper())
    private val tuned: TunedSession? = TunedSession.open(context, tuning)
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
        main.postDelayed(cap, maxPlayMs)
    }

    override fun stop() = finish(true)

    override fun release() {
        if (released) return
        finish(true)
        released = true
        tuned?.release()
    }

    private fun start(): MediaPlayer? {
        val media = MediaPlayer()
        return try {
            media.setAudioAttributes(attributes)
            tuned?.let { media.audioSessionId = it.id }
            when (source) {
                is SoundSource.Stored -> media.setDataSource(source.file.path)
                is SoundSource.BuiltIn -> context.resources.openRawResourceFd(source.sound).use(media::setDataSource)
                is SoundSource.Content -> media.setDataSource(context, source.uri)
            }
            media.setOnCompletionListener { finish(true) }
            media.setOnErrorListener { _, _, _ ->
                finish(false)
                true
            }
            // A local file, so preparing it here is quick.
            media.prepare()
            if (tuning.volume < 1f) media.setVolume(tuning.volume, tuning.volume)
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
