package com.sysadmindoc.callshield.ui.viewmodel

import android.content.Context
import android.net.Uri
import android.util.Log
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallerLabelFiles
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.model.ExternalBlocklistPreview
import com.sysadmindoc.callshield.data.model.ExternalBlocklistSubscription
import com.sysadmindoc.callshield.data.model.ListCatalogEntry
import com.sysadmindoc.callshield.data.remote.StrictOffline
import com.sysadmindoc.callshield.data.repository.FeedMirrorSave
import com.sysadmindoc.callshield.domain.usecase.SyncDatabaseUseCase
import com.sysadmindoc.callshield.service.CallLogScanner
import com.sysadmindoc.callshield.service.NotificationHelper
import com.sysadmindoc.callshield.service.SmsInboxScanner
import com.sysadmindoc.callshield.ui.StatusMessage
import com.sysadmindoc.callshield.ui.SyncState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

internal class SyncViewModelDelegate(
    private val appContext: Context,
    private val repo: SpamRepository,
    private val syncDatabase: SyncDatabaseUseCase,
    private val scope: CoroutineScope,
    private val actionFailed: CoroutineExceptionHandler,
) {
    val lastSyncTimestamp = repo.lastSyncTimestamp.screenState(scope, 0L)
    val databaseUpdated = repo.databaseUpdated.screenState(scope, "")
    val lastSyncSource = repo.lastSyncSource.screenState(scope, "")
    val externalBlocklistSubscriptions = repo.externalBlocklistSubscriptions.screenState(scope, emptyList())
    val listCatalog = repo.listCatalog.screenState(scope, emptyList())
    val feedMirrorUrl = repo.feedMirrorUrl.screenState(scope, null)

    private val _syncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val syncState: StateFlow<SyncState> = _syncState

    // Observe the row count directly from Room so it stays correct after any
    // mutation (sync, import, restore, manual block/unblock) without manual
    // refresh calls that were easy to forget on new write paths. Null until it's
    // been read: a 0 there made Home say "Setup needed" for a moment on every start.
    val spamCount: StateFlow<Int?> = repo.observeSpamCount().screenState(scope, null)

    private val _scanResult = MutableStateFlow<CallLogScanner.ScanResult?>(null)
    val scanResult: StateFlow<CallLogScanner.ScanResult?> = _scanResult

    private val _smsScanResult = MutableStateFlow<SmsInboxScanner.ScanResult?>(null)
    val smsScanResult: StateFlow<SmsInboxScanner.ScanResult?> = _smsScanResult

    private val _scanningCalls = MutableStateFlow(false)
    val scanningCalls: StateFlow<Boolean> = _scanningCalls

    private val _scanningSms = MutableStateFlow(false)
    val scanningSms: StateFlow<Boolean> = _scanningSms

    private val _externalBlocklistPreview = MutableStateFlow<ExternalBlocklistPreview?>(null)
    val externalBlocklistPreview: StateFlow<ExternalBlocklistPreview?> = _externalBlocklistPreview

    private val _externalBlocklistResult = MutableStateFlow<StatusMessage?>(null)
    val externalBlocklistResult: StateFlow<StatusMessage?> = _externalBlocklistResult

    private val _externalBlocklistUndo = MutableStateFlow<ExternalBlocklistSubscription?>(null)
    val externalBlocklistUndo: StateFlow<ExternalBlocklistSubscription?> = _externalBlocklistUndo

    private val _feedMirrorResult = MutableStateFlow<StatusMessage?>(null)
    val feedMirrorResult: StateFlow<StatusMessage?> = _feedMirrorResult

    fun clearExternalBlocklistResult() {
        _externalBlocklistPreview.value = null
        _externalBlocklistResult.value = null
        _externalBlocklistUndo.value = null
    }

    /** With [onlineOnce], one database sync goes online while offline mode stays on. */
    fun sync(
        showProgress: Boolean = true,
        onlineOnce: Boolean = false,
    ) {
        scope.launch(actionFailed) {
            _syncState.value = SyncState.Syncing
            if (showProgress) NotificationHelper.showSyncProgress(appContext)
            try {
                val result =
                    if (onlineOnce) {
                        StrictOffline.allowingRequestsOnce { syncDatabase(force = true) }
                    } else {
                        syncDatabase(force = true)
                    }
                // Sync now also picks up a new release notice and list
                // catalog, as the six-hour worker does. The one-time update
                // is the database alone.
                if (result.success && !result.offline && !onlineOnce) {
                    try {
                        repo.refreshAppReleaseNotice()
                        repo.refreshListCatalog()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(MAIN_VIEW_MODEL_TAG, "Release notice or list catalog refresh failed", e)
                    }
                }
                _syncState.value =
                    if (result.success) {
                        if (result.warning) {
                            SyncState.Warning(result.message)
                        } else {
                            SyncState.Success(result.message)
                        }
                    } else {
                        SyncState.Error(result.message)
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Left at Syncing, the Sync button would stay disabled until the app restarts.
                Log.e(MAIN_VIEW_MODEL_TAG, "Sync failed", e)
                _syncState.value = SyncState.Error(appContext.getString(R.string.action_failed))
            } finally {
                if (showProgress) NotificationHelper.hideSyncProgress(appContext)
            }
        }
    }

    fun previewExternalBlocklist(
        url: String,
        label: String = "",
        kind: String = ExternalBlocklistSubscription.KIND_BLOCKLIST,
    ) {
        _externalBlocklistUndo.value = null
        scope.launch(actionFailed) {
            val result = repo.previewExternalBlocklistSubscription(url, label, kind)
            _externalBlocklistPreview.value = result.preview
            _externalBlocklistResult.value = StatusMessage(result.message, result.success)
        }
    }

    fun applyExternalBlocklist(
        url: String,
        label: String = "",
        kind: String = ExternalBlocklistSubscription.KIND_BLOCKLIST,
    ) {
        _externalBlocklistUndo.value = null
        scope.launch(actionFailed) {
            val result = repo.applyExternalBlocklistSubscription(url, label, kind)
            _externalBlocklistPreview.value = if (result.success) null else result.preview
            _externalBlocklistResult.value = StatusMessage(result.message, result.success)
        }
    }

    fun importCallerLabelFile(uri: Uri) {
        _externalBlocklistUndo.value = null
        scope.launch(actionFailed) {
            val result = CallerLabelFiles.importFromUri(appContext, repo, uri)
            _externalBlocklistPreview.value = null
            _externalBlocklistResult.value = StatusMessage(result.message, result.success)
        }
    }

    fun addCatalogList(entry: ListCatalogEntry) {
        _externalBlocklistUndo.value = null
        scope.launch(actionFailed) {
            val result = repo.applyCatalogListSubscription(entry)
            _externalBlocklistPreview.value = null
            _externalBlocklistResult.value = StatusMessage(result.message, result.success)
        }
    }

    fun setExternalBlocklistEnabled(
        subscription: ExternalBlocklistSubscription,
        enabled: Boolean,
    ) {
        _externalBlocklistUndo.value = null
        scope.launch(actionFailed) {
            val result = repo.setExternalBlocklistSubscriptionEnabled(subscription.id, enabled)
            _externalBlocklistResult.value = StatusMessage(result.message, result.success)
        }
    }

    fun setExternalBlocklistMinReports(
        subscription: ExternalBlocklistSubscription,
        minReports: Int,
    ) {
        _externalBlocklistUndo.value = null
        scope.launch(actionFailed) {
            val result = repo.setExternalBlocklistMinReports(subscription.id, minReports)
            _externalBlocklistResult.value = StatusMessage(result.message, result.success)
        }
    }

    fun removeExternalBlocklist(subscription: ExternalBlocklistSubscription) {
        scope.launch(actionFailed) {
            val result = repo.removeExternalBlocklistSubscription(subscription.id)
            _externalBlocklistUndo.value = subscription.takeIf { result.success }
            _externalBlocklistResult.value = StatusMessage(result.message, result.success)
        }
    }

    fun undoRemoveExternalBlocklist() {
        val removed = _externalBlocklistUndo.value ?: return
        _externalBlocklistUndo.value = null
        scope.launch(actionFailed) {
            val result = repo.undoRemoveExternalBlocklistSubscription(removed.id)
            _externalBlocklistResult.value = StatusMessage(result.message, result.success)
        }
    }

    fun saveFeedMirror(url: String) {
        scope.launch(actionFailed) {
            _feedMirrorResult.value = StatusMessage(appContext.getString(R.string.settings_feed_mirror_checking), success = true)
            _feedMirrorResult.value =
                when (repo.saveFeedMirrorUrl(url)) {
                    FeedMirrorSave.SAVED -> StatusMessage(appContext.getString(R.string.settings_feed_mirror_saved), success = true)
                    FeedMirrorSave.INVALID -> StatusMessage(appContext.getString(R.string.settings_feed_mirror_invalid), success = false)
                    FeedMirrorSave.UNVERIFIED -> StatusMessage(appContext.getString(R.string.settings_feed_mirror_unverified), success = false)
                    FeedMirrorSave.OFFLINE -> StatusMessage(appContext.getString(R.string.settings_feed_mirror_offline), success = false)
                }
        }
    }

    fun removeFeedMirror() {
        scope.launch(actionFailed) {
            repo.setFeedMirrorUrl(null)
            _feedMirrorResult.value = StatusMessage(appContext.getString(R.string.settings_feed_mirror_removed), success = true)
        }
    }

    fun clearFeedMirrorResult() {
        _feedMirrorResult.value = null
    }

    fun scanCallLog() {
        if (_scanningCalls.value) return
        _scanningCalls.value = true
        scope.launch(actionFailed) {
            try {
                _scanResult.value = CallLogScanner.scan(appContext)
            } catch (e: Exception) {
                _scanResult.value =
                    CallLogScanner.ScanResult(
                        0,
                        0,
                        emptyList(),
                        error = scanFailedMessage("Call log scan failed", e),
                    )
            } finally {
                _scanningCalls.value = false
            }
        }
    }

    fun scanSmsInbox() {
        if (_scanningSms.value) return
        _scanningSms.value = true
        scope.launch(actionFailed) {
            try {
                _smsScanResult.value = SmsInboxScanner.scan(appContext)
            } catch (e: Exception) {
                _smsScanResult.value =
                    SmsInboxScanner.ScanResult(
                        0,
                        0,
                        emptyList(),
                        error = scanFailedMessage("Text inbox scan failed", e),
                    )
            } finally {
                _scanningSms.value = false
            }
        }
    }

    /** The exception's text is English and means little to the person, so it goes to the log and Home says what to do. */
    private fun scanFailedMessage(
        whatFailed: String,
        error: Throwable,
    ): String {
        Log.w(MAIN_VIEW_MODEL_TAG, whatFailed, error)
        return appContext.getString(R.string.dashboard_scan_failed)
    }
}
