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

/** Senior care's attention sounds (#53): the user's own files, and a built-in one saved as a ringtone. */
internal class AttentionSoundViewModelDelegate(
    private val appContext: Context,
    private val repo: SpamRepository,
    private val scope: CoroutineScope,
    private val actionFailed: CoroutineExceptionHandler,
) {
    /** Copies the sound at [uri] into the app and adds it to the list, picked. */
    fun add(uri: Uri) {
        scope.launch(actionFailed) {
            val message =
                try {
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
                } catch (e: TrustedMedia.ImportException) {
                    Log.w(MAIN_VIEW_MODEL_TAG, "An attention sound couldn't be read", e)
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
