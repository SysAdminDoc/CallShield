package com.sysadmindoc.callshield.service.senior

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.media.audiofx.LoudnessEnhancer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import androidx.annotation.VisibleForTesting
import java.util.Locale
import java.util.UUID

/**
 * How senior care's speech and chime play. The ringtone usage puts them on the
 * ring stream, routed the way Android routes a ringtone (the speaker plus the
 * one headset Android picks: Bluetooth over wired unless the wired one went in
 * last; the device choice is Android's, not ours), follows the ring volume,
 * and mutes on Silent and Vibrate. The speech content type tells them apart
 * from a real ringtone in [SystemRingAudio.ringtonePlaying].
 */
internal object SeniorAudioAttributes {
    val speech: AudioAttributes =
        AudioAttributes
            .Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

    val chime: AudioAttributes =
        AudioAttributes
            .Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
}

/** A session's timers on the main thread, all cancelled together. */
internal class MainScheduler : SeniorRingSession.Scheduler {
    private val handler = Handler(Looper.getMainLooper())
    private val token = Any()

    override fun postDelayed(
        delayMillis: Long,
        task: () -> Unit,
    ) {
        handler.postAtTime({ task() }, token, SystemClock.uptimeMillis() + delayMillis)
    }

    override fun cancelAll() = handler.removeCallbacksAndMessages(token)
}

internal class SystemRingAudio(
    context: Context,
) : SeniorRingSession.RingAudio {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val notificationManager = context.getSystemService(NotificationManager::class.java)

    override fun ringtonePlaying(): Boolean =
        try {
            audioManager.activePlaybackConfigurations.any {
                val attributes = it.audioAttributes
                attributes.usage == AudioAttributes.USAGE_NOTIFICATION_RINGTONE &&
                    attributes.contentType != AudioAttributes.CONTENT_TYPE_SPEECH
            }
        } catch (e: RuntimeException) {
            Log.w("SystemRingAudio", "Couldn't read the players", e)
            false
        }

    override fun doNotDisturb(): Boolean = RingerFloor.doNotDisturbOn(notificationManager)

    override fun ringVolume(): Int = audioManager.getStreamVolume(AudioManager.STREAM_RING)

    override fun maxRingVolume(): Int = audioManager.getStreamMaxVolume(AudioManager.STREAM_RING)

    override fun setRingVolume(index: Int) {
        try {
            audioManager.setStreamVolume(AudioManager.STREAM_RING, index, 0)
        } catch (e: SecurityException) {
            Log.w("SystemRingAudio", "Android refused the ring volume", e)
        }
    }
}

/** Keeps a raised ring volume across a process that dies mid-ring. */
internal class PrefsVolumeMemory(
    context: Context,
) : SeniorRingSession.VolumeMemory {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun save(
        from: Int,
        to: Int,
    ) {
        prefs
            .edit()
            .putInt(KEY_FROM, from)
            .putInt(KEY_TO, to)
            .apply()
    }

    override fun load(): Pair<Int, Int>? {
        if (!prefs.contains(KEY_FROM) || !prefs.contains(KEY_TO)) return null
        return prefs.getInt(KEY_FROM, 0) to prefs.getInt(KEY_TO, 0)
    }

    override fun clear() {
        prefs
            .edit()
            .remove(KEY_FROM)
            .remove(KEY_TO)
            .apply()
    }

    private companion object {
        const val PREFS = "senior_care_ring"
        const val KEY_FROM = "raised_from"
        const val KEY_TO = "raised_to"
    }
}

/**
 * Offline speech in the phone's language. It asks the engine for a voice that
 * needs no network and is installed; when the engine has none for the
 * language, the engine's own default for it speaks.
 *
 * The speech plays on the ring stream, the same as the ringtone it talks over,
 * so no volume can lift one above the other (#67). It gets an audio session of
 * its own with a loudness boost on it instead; the ringtone keeps its level.
 */
internal class TtsSpeaker(
    context: Context,
    private val attributes: AudioAttributes = SeniorAudioAttributes.speech,
) : SeniorRingSession.Speaker {
    private val main = Handler(Looper.getMainLooper())
    private val done = mutableMapOf<String, () -> Unit>()
    private var ready = false
    private var failed = false
    private var released = false
    private var waiting: Pair<String, () -> Unit>? = null

    /** The speech's own audio session and the boost on it; null speaks on the engine's own session. */
    @VisibleForTesting
    internal val boost: Pair<Int, LoudnessEnhancer>? = boostedSession(context)
    private val tts: TextToSpeech =
        TextToSpeech(context.applicationContext) { status -> main.post { onInit(status) } }

    override fun speak(
        text: String,
        onDone: () -> Unit,
    ) {
        when {
            released || failed -> main.post(onDone)
            !ready -> waiting = text to onDone
            else -> say(text, onDone)
        }
    }

    override fun stop() {
        waiting?.second?.let { main.post(it) }
        waiting = null
        if (ready) {
            try {
                tts.stop()
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't stop speech", e)
            }
        }
        finishAll()
    }

    override fun release() {
        if (released) return
        stop()
        released = true
        try {
            tts.shutdown()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't shut speech down", e)
        }
        try {
            boost?.second?.release()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't release the speech boost", e)
        }
    }

    private fun onInit(status: Int) {
        if (released) {
            return
        }
        if (status != TextToSpeech.SUCCESS) {
            failed = true
            waiting?.second?.let { main.post(it) }
            waiting = null
            return
        }
        try {
            tts.setAudioAttributes(attributes)
            pickVoice()
            tts.setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String) = Unit

                    override fun onDone(utteranceId: String) = finish(utteranceId)

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String) = finish(utteranceId)

                    override fun onError(
                        utteranceId: String,
                        errorCode: Int,
                    ) = finish(utteranceId)

                    override fun onStop(
                        utteranceId: String,
                        interrupted: Boolean,
                    ) = finish(utteranceId)
                },
            )
            ready = true
        } catch (e: RuntimeException) {
            Log.w(TAG, "Speech engine setup failed", e)
            failed = true
        }
        waiting?.let { (text, onDone) ->
            waiting = null
            if (ready) say(text, onDone) else main.post(onDone)
        }
    }

    private fun pickVoice() {
        val locale = Locale.getDefault()
        val offline =
            try {
                tts.voices
                    .orEmpty()
                    .filter { voice ->
                        voice.locale.language == locale.language &&
                            !voice.isNetworkConnectionRequired &&
                            TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features.orEmpty()
                    }.sortedWith(
                        compareByDescending<Voice> { it.locale.country == locale.country }.thenByDescending { it.quality },
                    ).firstOrNull()
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't list voices", e)
                null
            }
        if (offline != null) tts.voice = offline else tts.language = locale
    }

    private fun say(
        text: String,
        onDone: () -> Unit,
    ) {
        val id = UUID.randomUUID().toString()
        done[id] = onDone
        val params =
            Bundle().apply {
                putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, id)
                boost?.let { (session, _) -> putInt(TextToSpeech.Engine.KEY_PARAM_SESSION_ID, session) }
            }
        val result =
            try {
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, id)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't speak", e)
                TextToSpeech.ERROR
            }
        if (result != TextToSpeech.SUCCESS) finish(id)
    }

    private fun finish(id: String) {
        main.post { done.remove(id)?.invoke() }
    }

    private fun finishAll() {
        val pending = done.values.toList()
        done.clear()
        pending.forEach { main.post(it) }
    }

    internal companion object {
        private const val TAG = "TtsSpeaker"

        /** About twice as loud to the ear; the effect's limiter keeps it from clipping. */
        private const val SPEECH_BOOST_MB = 1_000

        /**
         * A fresh audio session with the boost on it, or null to play on the
         * player's own. A person's ring sound (RingClip) gets one too.
         */
        fun boostedSession(context: Context): Pair<Int, LoudnessEnhancer>? {
            var effect: LoudnessEnhancer? = null
            return try {
                val session = context.getSystemService(AudioManager::class.java)?.generateAudioSessionId() ?: AudioManager.ERROR
                if (session <= 0) return null
                effect = LoudnessEnhancer(session)
                effect.setTargetGain(SPEECH_BOOST_MB)
                if (effect.setEnabled(true) != AudioEffect.SUCCESS) {
                    effect.release()
                    null
                } else {
                    session to effect
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "Speech plays without a loudness boost", e)
                effect?.release()
                null
            }
        }
    }
}
