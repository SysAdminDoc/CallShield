package com.sysadmindoc.callshield.ui.viewmodel

import android.content.Context
import android.net.Uri
import android.util.Log
import android.widget.Toast
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.TrustedMedia
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import com.sysadmindoc.callshield.ui.UndoableRemoval
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Photos and ring sounds of trusted entries (#60). */
internal class TrustedMediaViewModelDelegate(
    private val appContext: Context,
    private val repo: SpamRepository,
    private val scope: CoroutineScope,
    private val actionFailed: CoroutineExceptionHandler,
    private val startupFailed: CoroutineExceptionHandler,
) {
    /**
     * The files an Undo can still bring back, once for each Undo: two entries
     * can share a file, and removals of both can be waiting.
     */
    private val held = mutableListOf<String>()

    /** One change at a time, so a file isn't deleted while a removal is just taking hold of it. */
    private val changes = Mutex()

    fun setPhoto(
        id: Long,
        uri: Uri,
        cleanup: () -> Unit,
    ) = importFile(id, uri, ring = false, cleanup = cleanup)

    fun setRing(
        id: Long,
        uri: Uri,
    ) = importFile(id, uri, ring = true)

    fun removePhoto(
        id: Long,
        onRemoved: (UndoableRemoval) -> Unit,
    ) = clearFile(id, ring = false, onRemoved = onRemoved)

    fun removeRing(
        id: Long,
        onRemoved: (UndoableRemoval) -> Unit,
    ) = clearFile(id, ring = true, onRemoved = onRemoved)

    fun saveRingCopy(
        name: String,
        target: Uri,
    ) {
        scope.launch(actionFailed) {
            val saved = withContext(Dispatchers.IO) { TrustedMedia.copyTo(appContext, name, target) }
            toast(if (saved) R.string.trusted_ring_copy_saved else R.string.action_failed)
        }
    }

    fun forgetRemoved(removed: List<WhitelistEntry>) {
        scope.launch(startupFailed) { changes.withLock { repo.forgetTrustedMediaOf(removed, held.toSet()) } }
    }

    private fun importFile(
        id: Long,
        uri: Uri,
        ring: Boolean,
        cleanup: () -> Unit = {},
    ) {
        scope.launch {
            val message =
                try {
                    val name =
                        withContext(Dispatchers.IO) {
                            if (ring) TrustedMedia.importRing(appContext, uri) else TrustedMedia.importPhoto(appContext, uri)
                        }
                    // When the entry went while the file copied, the new file goes too.
                    val previous = changes.withLock { setFile(id, ring, name).also { forget(it ?: name) } }
                    when {
                        previous == null -> R.string.action_failed
                        ring -> R.string.trusted_ring_saved
                        else -> R.string.trusted_photo_saved
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: TrustedMedia.ImportException) {
                    Log.w(MAIN_VIEW_MODEL_TAG, "A trusted ${if (ring) "ring sound" else "photo"} couldn't be read", e)
                    when {
                        e.failure == TrustedMedia.Failure.TOO_BIG -> R.string.trusted_ring_too_big
                        ring -> R.string.trusted_ring_unreadable
                        else -> R.string.trusted_photo_unreadable
                    }
                } catch (e: Exception) {
                    Log.e(MAIN_VIEW_MODEL_TAG, "Storing a trusted ${if (ring) "ring sound" else "photo"} failed", e)
                    R.string.action_failed
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) { cleanup() }
                }
            toast(message)
        }
    }

    /** Takes the file off the entry at once. [onRemoved] gets its Undo, and the file goes once that has passed. */
    private fun clearFile(
        id: Long,
        ring: Boolean,
        onRemoved: (UndoableRemoval) -> Unit,
    ) {
        scope.launch(actionFailed) {
            val removed =
                changes.withLock {
                    setFile(id, ring, "").orEmpty().also { if (it.isNotEmpty()) held += it }
                }
            // Gone already: the first of two taps has the Undo.
            if (removed.isEmpty()) return@launch
            onRemoved(UndoableRemoval(undo = { putBack(id, ring, removed) }, settle = { letGo(removed) }))
        }
    }

    private fun putBack(
        id: Long,
        ring: Boolean,
        file: String,
    ) {
        scope.launch(actionFailed) {
            changes.withLock {
                held -= file
                // One picked since the removal goes now, and [file] itself when the entry is gone.
                forget(setFile(id, ring, file) ?: file)
            }
        }
    }

    private fun letGo(file: String) {
        scope.launch(startupFailed) {
            changes.withLock {
                held -= file
                forget(file)
            }
        }
    }

    /** Points the entry at [file] ("" for none); what it named before, or null when it's gone. */
    private suspend fun setFile(
        id: Long,
        ring: Boolean,
        file: String,
    ): String? = if (ring) repo.setWhitelistRing(id, file) else repo.setWhitelistPhoto(id, file)

    private suspend fun forget(file: String) = repo.forgetTrustedMediaFile(file, held.toSet())

    private fun toast(message: Int) = Toast.makeText(appContext, appContext.getString(message), Toast.LENGTH_SHORT).show()
}
