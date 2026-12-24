package com.sysadmindoc.callshield.ui

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import com.sysadmindoc.callshield.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * What a removal leaves for its Undo. [undo] puts back exactly what was there;
 * [settle] lets go of it for good, like the file it named. One of the two
 * runs, once.
 */
class UndoableRemoval(
    val undo: () -> Unit,
    val settle: () -> Unit,
)

/** The Undo a card offers for what its buttons remove, shown by a [CardSnackbarHost] on [host]. */
internal class CardUndo(
    val host: SnackbarHostState,
    private val scope: CoroutineScope,
    private val undoLabel: String,
) {
    /**
     * Shows [message] with an Undo, in place of the one before it, which
     * settles. So does this one once it has passed, or when the card leaves
     * the screen and takes the Undo with it.
     */
    fun offer(
        message: String,
        removal: UndoableRemoval,
    ) {
        // Undispatched, so a card that's gone by now still settles it.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var undone = false
            try {
                host.currentSnackbarData?.dismiss()
                val result = host.showSnackbar(message, actionLabel = undoLabel, duration = SnackbarDuration.Long)
                undone = result == SnackbarResult.ActionPerformed
            } finally {
                if (undone) removal.undo() else removal.settle()
            }
        }
    }
}

@Composable
internal fun rememberCardUndo(): CardUndo {
    val scope = rememberCoroutineScope()
    val undoLabel = stringResource(R.string.profile_undo)
    return remember(scope, undoLabel) { CardUndo(SnackbarHostState(), scope, undoLabel) }
}
