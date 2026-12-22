package com.sysadmindoc.callshield.ui.viewmodel

import android.content.Context
import android.util.Log
import android.widget.Toast
import com.sysadmindoc.callshield.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal const val MAIN_VIEW_MODEL_TAG = "MainViewModel"
private const val STATE_SHARING_TIMEOUT_MS = 5_000L

internal fun <T> Flow<T>.screenState(
    scope: CoroutineScope,
    initial: T,
): StateFlow<T> =
    catch { e -> Log.e(MAIN_VIEW_MODEL_TAG, "Screen data failed", e) }
        .stateIn(scope, SharingStarted.WhileSubscribed(STATE_SHARING_TIMEOUT_MS), initial)

internal fun launchUndoAction(
    scope: CoroutineScope,
    actionFailed: CoroutineExceptionHandler,
    appContext: Context,
    what: String,
    undo: suspend () -> Unit,
) {
    scope.launch(actionFailed) {
        try {
            undo()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(MAIN_VIEW_MODEL_TAG, "Undo of $what failed", e)
            Toast.makeText(appContext, appContext.getString(R.string.undo_failed), Toast.LENGTH_LONG).show()
        }
    }
}

internal fun launchExportAction(
    scope: CoroutineScope,
    actionFailed: CoroutineExceptionHandler,
    appContext: Context,
    work: suspend () -> Unit,
) {
    scope.launch(actionFailed) {
        try {
            work()
        } catch (e: Exception) {
            Log.w(MAIN_VIEW_MODEL_TAG, "Export failed", e)
            Toast
                .makeText(appContext, appContext.getString(R.string.export_share_failed), Toast.LENGTH_LONG)
                .show()
        }
    }
}
