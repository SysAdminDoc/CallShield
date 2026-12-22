package com.sysadmindoc.callshield.ui.viewmodel

import android.content.Context
import android.net.Uri
import android.util.Log
import android.widget.Toast
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.TrustedMedia
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Photos and ring sounds of trusted entries (#60). */
internal class TrustedMediaViewModelDelegate(
    private val appContext: Context,
    private val repo: SpamRepository,
    private val scope: CoroutineScope,
    private val actionFailed: CoroutineExceptionHandler,
    private val startupFailed: CoroutineExceptionHandler,
) {
    fun setPhoto(
        id: Long,
        uri: Uri,
        cleanup: () -> Unit,
    ) = importFile(id, uri, ring = false, cleanup = cleanup)

    fun setRing(
        id: Long,
        uri: Uri,
    ) = importFile(id, uri, ring = true)

    fun removePhoto(id: Long) = clearFile(id, ring = false)

    fun removeRing(id: Long) = clearFile(id, ring = true)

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
        scope.launch(startupFailed) { repo.forgetTrustedMediaOf(removed) }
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
                    val previous = if (ring) repo.setWhitelistRing(id, name) else repo.setWhitelistPhoto(id, name)
                    withContext(Dispatchers.IO) {
                        // The entry went while the file copied: the new file goes too.
                        TrustedMedia.delete(appContext, if (previous == null) name else previous)
                    }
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

    private fun clearFile(
        id: Long,
        ring: Boolean,
    ) {
        scope.launch(actionFailed) {
            val previous = if (ring) repo.setWhitelistRing(id, "") else repo.setWhitelistPhoto(id, "")
            withContext(Dispatchers.IO) { TrustedMedia.delete(appContext, previous) }
            toast(if (ring) R.string.trusted_ring_removed else R.string.trusted_photo_removed)
        }
    }

    private fun toast(message: Int) = Toast.makeText(appContext, appContext.getString(message), Toast.LENGTH_SHORT).show()
}
