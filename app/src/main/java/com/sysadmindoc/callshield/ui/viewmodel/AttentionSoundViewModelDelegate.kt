package com.sysadmindoc.callshield.ui.viewmodel

import android.content.Context
import android.net.Uri
import android.util.Log
import android.widget.Toast
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.AttentionSound
import com.sysadmindoc.callshield.data.OwnSound
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.TrustedMedia
import com.sysadmindoc.callshield.service.senior.RingtoneSaver
import com.sysadmindoc.callshield.ui.UndoableRemoval
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Senior care's sounds: the user's own attention sounds (#53) and reminder
 * recording (#65), and a built-in sound saved as a ringtone.
 */
internal class AttentionSoundViewModelDelegate(
    private val appContext: Context,
    private val repo: SpamRepository,
    private val scope: CoroutineScope,
    private val actionFailed: CoroutineExceptionHandler,
) {
    /** Copies the sound at [uri] into the app and adds it to the list, picked. */
    fun add(uri: Uri) {
        importSound {
            val (file, title) =
                withContext(Dispatchers.IO) {
                    TrustedMedia.importRing(appContext, uri) to TrustedMedia.titleOf(appContext, uri)
                }
            if (keep(file, title)) {
                R.string.settings_senior_attention_own_added
            } else {
                // Five are in the list already: the copy goes again.
                withContext(Dispatchers.IO) { TrustedMedia.delete(appContext, file) }
                R.string.settings_senior_attention_own_full
            }
        }
    }

    /** Runs [store], which hands back the toast for how it went, or says why the sound couldn't be read. */
    private fun importSound(store: suspend () -> Int) {
        scope.launch(actionFailed) {
            val message =
                try {
                    store()
                } catch (e: TrustedMedia.ImportException) {
                    Log.w(MAIN_VIEW_MODEL_TAG, "A sound couldn't be read", e)
                    if (e.failure == TrustedMedia.Failure.TOO_BIG) R.string.trusted_ring_too_big else R.string.trusted_ring_unreadable
                }
            toast(message)
        }
    }

    private suspend fun keep(
        file: String,
        title: String?,
    ): Boolean {
        var kept = false
        repo.updateSeniorCare { care ->
            kept = care.ownSounds.size < OwnSound.MAX_SOUNDS
            if (!kept) return@updateSeniorCare care
            val name = title?.take(OwnSound.MAX_NAME) ?: appContext.getString(R.string.settings_senior_attention_own_unnamed, care.ownSounds.size + 1)
            care.copy(ownSounds = care.ownSounds + OwnSound(file, name))
        }
        return kept
    }

    /** Takes an own sound off the list. [onRemoved] gets its Undo, and the file goes once that has passed. */
    fun remove(
        file: String,
        onRemoved: (UndoableRemoval) -> Unit,
    ) {
        scope.launch(actionFailed) {
            var removed: IndexedValue<OwnSound>? = null
            repo.updateSeniorCare { care ->
                removed = care.ownSounds.withIndex().find { it.value.file == file }
                care.copy(ownSounds = care.ownSounds.filterNot { it.file == file })
            }
            // Gone already: the first of two taps has the Undo.
            val sound = removed ?: return@launch
            onRemoved(UndoableRemoval(undo = { putBack(sound) }, settle = { forget(file) }))
        }
    }

    /** Puts [removed] back in its old place on the list, unless five others are on it by now. */
    private fun putBack(removed: IndexedValue<OwnSound>) {
        scope.launch(actionFailed) {
            var full = false
            repo.updateSeniorCare { care ->
                full = care.ownSounds.size >= OwnSound.MAX_SOUNDS
                if (full) return@updateSeniorCare care
                val sounds = care.ownSounds.toMutableList()
                sounds.add(removed.index.coerceAtMost(sounds.size), removed.value)
                care.copy(ownSounds = sounds)
            }
            if (full) {
                repo.forgetTrustedMediaFile(removed.value.file)
                toast(R.string.settings_senior_attention_own_full)
            }
        }
    }

    /** Copies the sound at [uri] into the app as the reminder's recording. The one before it goes. */
    fun setReminderRecording(uri: Uri) =
        importSound {
            val file = withContext(Dispatchers.IO) { TrustedMedia.importRing(appContext, uri) }
            repo.forgetTrustedMediaFile(swapReminderRecording(file))
            R.string.settings_senior_reminder_recording_saved
        }

    /** Reminders go back to the chime. [onRemoved] gets the Undo, and the file goes once that has passed. */
    fun removeReminderRecording(onRemoved: (UndoableRemoval) -> Unit) {
        scope.launch(actionFailed) {
            val file = swapReminderRecording("")
            // Gone already: the first of two taps has the Undo.
            if (file.isEmpty()) return@launch
            val undo: () -> Unit = {
                // One picked since the removal goes now.
                scope.launch(actionFailed) { repo.forgetTrustedMediaFile(swapReminderRecording(file)) }
            }
            onRemoved(UndoableRemoval(undo = undo, settle = { forget(file) }))
        }
    }

    /** Sets the reminder's recording ("" for none) and hands back the one it had. */
    private suspend fun swapReminderRecording(file: String): String {
        var previous = ""
        repo.updateSeniorCare { care ->
            previous = care.reminderRecording
            care.copy(reminderRecording = file)
        }
        return previous
    }

    private fun forget(file: String) {
        scope.launch(actionFailed) { repo.forgetTrustedMediaFile(file) }
    }

    /** Saves a built-in sound to the phone's ringtones, then calls [onSaved] so the screen can open Android's sound settings. */
    fun saveAsRingtone(
        sound: AttentionSound,
        onSaved: () -> Unit,
    ) {
        scope.launch(actionFailed) {
            val saved = withContext(Dispatchers.IO) { RingtoneSaver.save(appContext, sound) }
            toast(if (saved) R.string.settings_senior_attention_ringtone_saved else R.string.action_failed, Toast.LENGTH_LONG)
            if (saved) onSaved()
        }
    }

    private fun toast(
        message: Int,
        length: Int = Toast.LENGTH_SHORT,
    ) = Toast.makeText(appContext, appContext.getString(message), length).show()
}
