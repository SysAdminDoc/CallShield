package com.sysadmindoc.callshield.ui.viewmodel

import android.content.Context
import android.net.Uri
import android.widget.Toast
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.BackupRestore
import com.sysadmindoc.callshield.data.BlocklistExporter
import com.sysadmindoc.callshield.data.KeywordImportOutcome
import com.sysadmindoc.callshield.data.KeywordListTransfer
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.TrustedListTransfer
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.domain.usecase.ExportLogsUseCase
import com.sysadmindoc.callshield.ui.StatusMessage
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal class BackupExportViewModelDelegate(
    private val appContext: Context,
    private val repo: SpamRepository,
    private val exportLogs: ExportLogsUseCase,
    private val scope: CoroutineScope,
    private val actionFailed: CoroutineExceptionHandler,
    private val currentUserBlockedNumbers: () -> List<SpamNumber>,
) {
    private companion object {
        /** How long a Replace restore can be undone. */
        const val RESTORE_UNDO_WINDOW_MS = 30_000L
    }

    private val _importResult = MutableStateFlow<String?>(null)
    val importResult: StateFlow<String?> = _importResult

    private val _keywordImport = MutableStateFlow<KeywordImportOutcome?>(null)
    val keywordImport: StateFlow<KeywordImportOutcome?> = _keywordImport

    private val _restoreResult = MutableStateFlow<StatusMessage?>(null)
    val restoreResult: StateFlow<StatusMessage?> = _restoreResult

    private val _restoreUndo = MutableStateFlow<BackupRestore.RestoreUndo?>(null)
    private var restoreUndoExpiry: Job? = null
    val restoreUndo: StateFlow<BackupRestore.RestoreUndo?> = _restoreUndo

    private val _restorePreview = MutableStateFlow<BackupRestore.RestorePreview?>(null)
    val restorePreview: StateFlow<BackupRestore.RestorePreview?> = _restorePreview

    fun clearImportResult() {
        _importResult.value = null
    }

    fun clearKeywordImport() {
        _keywordImport.value = null
    }

    fun clearRestoreResult() {
        _restoreResult.value = null
        setRestoreUndo(null)
    }

    fun clearRestorePreview() {
        _restorePreview.value = null
    }

    private fun setRestoreUndo(undo: BackupRestore.RestoreUndo?) {
        restoreUndoExpiry?.cancel()
        _restoreUndo.value = undo
        restoreUndoExpiry =
            undo?.let {
                scope.launch(actionFailed) {
                    delay(RESTORE_UNDO_WINDOW_MS)
                    _restoreUndo.value = null
                }
            }
    }

    fun exportTrusted(format: String) {
        launchExportAction(scope, actionFailed, appContext) {
            val entries = repo.getPermanentWhitelist()
            TrustedListTransfer.exportAndShare(appContext, entries, format)
        }
    }

    fun importTrusted(uri: Uri) {
        scope.launch(actionFailed) {
            _importResult.value = TrustedListTransfer.importFromUri(appContext, repo, uri)
        }
    }

    fun exportKeywords(format: String) {
        launchExportAction(scope, actionFailed, appContext) {
            KeywordListTransfer.exportAndShare(appContext, repo.getAllKeywordRules().first(), format)
        }
    }

    fun importKeywords(uri: Uri) {
        scope.launch(actionFailed) {
            _keywordImport.value = KeywordListTransfer.importFromUri(appContext, repo, uri)
        }
    }

    fun undoKeywordImport(addedIds: List<Long>) {
        launchUndoAction(scope, actionFailed, appContext, "a keyword import") { repo.removeKeywordRules(addedIds) }
    }

    fun exportBlocklist() {
        val numbers = currentUserBlockedNumbers()
        if (numbers.isEmpty()) return
        launchExportAction(scope, actionFailed, appContext) {
            exportLogs.exportBlocklist(numbers)
        }
    }

    fun importBlocklist(uri: Uri) {
        scope.launch(actionFailed) {
            val result = BlocklistExporter.importFromUri(appContext, uri)
            _importResult.value = result.message
        }
    }

    fun backup(
        sections: Set<BackupRestore.BackupSection> = BackupRestore.defaultExportSections,
        passphrase: CharArray? = null,
    ) {
        val ownedPassphrase = passphrase?.copyOf()
        passphrase?.fill('\u0000')
        launchExportAction(scope, actionFailed, appContext) {
            try {
                BackupRestore.shareBackup(appContext, sections, ownedPassphrase)
            } finally {
                ownedPassphrase?.fill('\u0000')
            }
        }
    }

    /** Saves a backup to [target] and says so, since no share sheet shows that it worked. */
    fun saveBackup(
        target: Uri,
        sections: Set<BackupRestore.BackupSection>,
        passphrase: CharArray? = null,
    ) {
        val ownedPassphrase = passphrase?.copyOf()
        passphrase?.fill('\u0000')
        launchExportAction(scope, actionFailed, appContext) {
            try {
                BackupRestore.saveBackup(appContext, target, sections, ownedPassphrase)
            } finally {
                ownedPassphrase?.fill('\u0000')
            }
            Toast.makeText(appContext, appContext.getString(R.string.backup_saved), Toast.LENGTH_SHORT).show()
        }
    }

    fun restore(
        uri: Uri,
        sections: Set<BackupRestore.BackupSection> = BackupRestore.defaultRestoreSections,
        passphrase: CharArray? = null,
    ) {
        val ownedPassphrase = passphrase?.copyOf()
        passphrase?.fill('\u0000')
        setRestoreUndo(null)
        scope.launch(actionFailed) {
            try {
                val result = BackupRestore.previewRestoreFromUri(appContext, uri, sections, ownedPassphrase)
                if (result.success) {
                    _restorePreview.value = result.preview
                    _restoreResult.value = null
                } else {
                    _restorePreview.value = null
                    _restoreResult.value = StatusMessage(result.message, success = false)
                }
            } finally {
                ownedPassphrase?.fill('\u0000')
            }
        }
    }

    fun applyRestore(mode: BackupRestore.RestoreMode) {
        val preview =
            _restorePreview.value ?: run {
                _restoreResult.value =
                    StatusMessage(appContext.getString(R.string.backup_restore_no_preview), success = false)
                return
            }
        scope.launch(actionFailed) {
            val result = BackupRestore.restoreFromPreview(appContext, preview, mode)
            setRestoreUndo(result.undo)
            _restoreResult.value = StatusMessage(result.message, result.success)
            if (result.success) {
                _restorePreview.value = null
            }
        }
    }

    fun undoRestore() {
        val undo = _restoreUndo.value ?: return
        setRestoreUndo(null)
        scope.launch(actionFailed) {
            val result = BackupRestore.undoRestore(appContext, undo)
            _restoreResult.value =
                StatusMessage(
                    appContext.getString(
                        if (result.success) R.string.backup_restore_undone else R.string.backup_restore_undo_failed,
                    ),
                    result.success,
                )
        }
    }

    fun exportLog(includeRawSmsBodies: Boolean = false) {
        launchExportAction(scope, actionFailed, appContext) {
            val exported =
                exportLogs.exportBlockedLog(
                    readBatch = { beforeTimestamp, beforeId, limit ->
                        repo.readBlockedCallsBatch(beforeTimestamp, beforeId, limit)
                    },
                    includeRawSmsBodies = includeRawSmsBodies,
                )
            if (!exported) {
                Toast
                    .makeText(appContext, appContext.getString(R.string.export_log_empty), Toast.LENGTH_SHORT)
                    .show()
                return@launchExportAction
            }
        }
    }

    fun exportRedressLog() {
        launchExportAction(scope, actionFailed, appContext) {
            val exported =
                exportLogs.exportRedressLog { beforeTimestamp, beforeId, limit ->
                    repo.readBlockedCallsBatch(beforeTimestamp, beforeId, limit)
                }
            if (!exported) {
                Toast
                    .makeText(appContext, appContext.getString(R.string.export_redress_empty), Toast.LENGTH_SHORT)
                    .show()
                return@launchExportAction
            }
        }
    }
}
