package com.sysadmindoc.callshield.service.senior

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.media.AudioManager
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.WorkerThread
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.AttentionRotation
import com.sysadmindoc.callshield.data.AttentionSound
import com.sysadmindoc.callshield.data.SeniorCareSettings
import com.sysadmindoc.callshield.data.SoundTuning
import com.sysadmindoc.callshield.data.TrustedMedia
import java.io.IOException
import java.time.LocalDate

/** Which attention sound a ring gets (#53), and the players for the ring and for the Play button in Settings. */
internal object AttentionPlayer {
    private const val PREFS = "senior_attention_sound"
    private const val KEY_LAST = "last"

    /** This ring's sound, chosen once and kept for the whole ring; null when there's none to play. */
    fun forRing(
        context: Context,
        settings: SeniorCareSettings,
        today: Long = LocalDate.now().toEpochDay(),
    ): SeniorRingSession.ClipPlayer? {
        if (!settings.playAttention) return null
        // An own sound whose file is gone (a phone restored from Android's backup) is passed over.
        val sources = settings.attentionPicks.mapNotNull { id -> source(context, id)?.let { id to it } }.toMap()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id =
            AttentionRotation.pick(
                picks = sources.keys.toList(),
                rotation = settings.attentionRotation,
                last = prefs.getString(KEY_LAST, null),
                since = settings.attentionSince.toLong(),
                today = today,
            ) ?: return null
        val clip = RingClip(context, sources.getValue(id), settings.soundTuning)
        return object : SeniorRingSession.ClipPlayer by clip {
            override fun play(onDone: (Boolean) -> Unit) {
                // Written down once it's heard: a ring that a person's own sound took doesn't use up a turn.
                prefs.edit().putString(KEY_LAST, id).apply()
                clip.play(onDone)
            }
        }
    }

    /** What [id], a built-in sound's id or an own sound's file name, plays from; null when it's gone. */
    fun source(
        context: Context,
        id: String,
    ): SoundSource? = AttentionSound.of(id)?.let { SoundSource.BuiltIn(it.sound) } ?: TrustedMedia.file(context, id)?.let { SoundSource.Stored(it) }
}

/** The Play buttons in Settings: one sound at a time, on the ring stream, so it's as loud as it will be during a call. */
internal class AttentionPreview(
    private val context: Context,
) {
    enum class Start {
        PLAYING,

        /** On Silent or Vibrate the ring stream makes no sound. */
        RINGER_OFF,

        UNREADABLE,
    }

    private var clip: RingClip? = null

    /** Plays [id] once, up to [maxPlayMs]; [onDone] says whether it could, and isn't called for a sound another one replaced. */
    fun play(
        id: String,
        tuning: SoundTuning,
        maxPlayMs: Long = RingClip.MAX_PLAY_MS,
        onDone: (Boolean) -> Unit,
    ): Start {
        stop()
        if (context.getSystemService(AudioManager::class.java)?.ringerMode != AudioManager.RINGER_MODE_NORMAL) return Start.RINGER_OFF
        val source = AttentionPlayer.source(context, id) ?: return Start.UNREADABLE
        val player = RingClip(context, source, tuning, maxPlayMs = maxPlayMs)
        clip = player
        player.play { played ->
            if (clip === player) {
                stop()
                onDone(played)
            }
        }
        return Start.PLAYING
    }

    fun stop() {
        clip?.release()
        clip = null
    }
}

/**
 * Puts a built-in sound among the phone's own ringtones, so the ring itself
 * can be that sound. An app may add to the Ringtones folder and find its own
 * files there with no permission from Android 10 on.
 */
internal object RingtoneSaver {
    private const val TAG = "RingtoneSaver"
    private const val FOLDER = "Ringtones/"
    private val collection: Uri get() = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    /** Saves [sound], or finds the copy saved before. False when Android refused it. A second tap waits for the first. */
    @WorkerThread
    @Synchronized
    fun save(
        context: Context,
        sound: AttentionSound,
    ): Boolean {
        // Android's ringtone list shows the file's name, so it's the one Settings shows.
        val name = context.getString(R.string.settings_senior_attention_ringtone_name, context.getString(sound.label)) + ".ogg"
        var added: Uri? = null
        return try {
            if (isSaved(context, name)) return true
            val resolver = context.contentResolver
            val pending =
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "audio/ogg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
                    put(MediaStore.Audio.AudioColumns.IS_RINGTONE, true)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            val target = resolver.insert(collection, pending) ?: return false
            added = target
            val output = resolver.openOutputStream(target) ?: throw IOException("No stream for the ringtone")
            output.use { out -> context.resources.openRawResource(sound.sound).use { it.copyTo(out) } }
            resolver.update(target, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            true
        } catch (e: IOException) {
            failed(context, added, e)
        } catch (e: RuntimeException) {
            failed(context, added, e)
        }
    }

    private fun isSaved(
        context: Context,
        name: String,
    ): Boolean =
        context.contentResolver
            .query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                arrayOf(name, FOLDER),
                null,
            )?.use(Cursor::moveToFirst) == true

    private fun failed(
        context: Context,
        added: Uri?,
        cause: Exception,
    ): Boolean {
        Log.w(TAG, "Couldn't save the ringtone", cause)
        try {
            // A half-written ringtone would show in the list and play nothing.
            if (added != null) context.contentResolver.delete(added, null, null)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't take the unfinished ringtone back out", e)
        }
        return false
    }
}
