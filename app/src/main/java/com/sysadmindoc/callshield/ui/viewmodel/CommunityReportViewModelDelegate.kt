package com.sysadmindoc.callshield.ui.viewmodel

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import com.sysadmindoc.callshield.BuildConfig
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CommunityContributor
import com.sysadmindoc.callshield.data.EmergencyNumberFloor
import com.sysadmindoc.callshield.data.FalsePositiveReport
import com.sysadmindoc.callshield.data.OperatorReporting
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.SpamSharer
import com.sysadmindoc.callshield.data.repository.BlocklistRepository
import com.sysadmindoc.callshield.domain.model.SpamCheckResult
import com.sysadmindoc.callshield.domain.usecase.ManageBlocklistUseCase
import com.sysadmindoc.callshield.service.BlockedCallEnder
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.StatusMessage
import com.sysadmindoc.callshield.ui.rateLimitedMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class CommunityReportViewModelDelegate(
    private val appContext: Context,
    private val repo: SpamRepository,
    private val manageBlocklist: ManageBlocklistUseCase,
    private val rulesDelegate: RulesViewModelDelegate,
    private val scope: CoroutineScope,
    private val appScope: CoroutineScope,
    private val actionFailed: CoroutineExceptionHandler,
) {
    private companion object {
        /** How long Not spam waits before it goes out, so its snackbar's Undo can take it back. */
        const val NOT_SPAM_UNDO_WINDOW_MS = 5_000L
    }

    private val _contributeResult = MutableStateFlow<StatusMessage?>(null)
    val contributeResult: StateFlow<StatusMessage?> = _contributeResult

    private val _reportOutcome = MutableStateFlow<MainViewModel.ReportOutcome?>(null)
    val reportOutcome: StateFlow<MainViewModel.ReportOutcome?> = _reportOutcome

    // Screens save these ids across a rotation and a process restart, so a
    // new process starts past any id the last one handed out.
    private var reportRequests = SystemClock.elapsedRealtime()
    private var reportJob: Job? = null

    private val _operatorReport = MutableStateFlow<MainViewModel.OperatorReport?>(null)

    /** Set where Report has nothing to send ([OperatorReporting]); the root shows it as a sheet. */
    val operatorReport: StateFlow<MainViewModel.OperatorReport?> = _operatorReport

    private val _notSpamOutcome = MutableStateFlow<MainViewModel.NotSpamOutcome?>(null)
    val notSpamOutcome: StateFlow<MainViewModel.NotSpamOutcome?> = _notSpamOutcome
    private var notSpamRequests = SystemClock.elapsedRealtime()

    private data class HeldNotSpam(
        val requestId: Long,
        val number: String,
        val description: String,
        val job: Job,
    )

    private val pendingNotSpam = mutableMapOf<String, HeldNotSpam>()
    private val pickedNumbersLock = Mutex()

    val communityReports = repo.communityReports.screenState(scope, emptyList())

    fun clearContributeResult() {
        _contributeResult.value = null
    }

    fun reportSpam(
        number: String,
        type: String,
        blockHere: Boolean,
    ): Long? {
        if (reportJob?.isActive == true) return null
        val requestId = ++reportRequests
        val reportType = type.ifBlank { "spam" }
        reportJob =
            scope.launch(actionFailed) {
                val blockUndo =
                    if (blockHere) {
                        rulesDelegate
                            .blockNumberUndoable(number, reportType, appContext.getString(R.string.detail_blocked_from_report))
                            .getOrNull()
                    } else {
                        null
                    }
                if (OperatorReporting.appliesTo(appContext)) {
                    showOperatorReport(listOfNotNull(blockUndo))
                    return@launch
                }
                val result = CommunityContributor.contribute(appContext, repo.senderPhoneNumber(number), reportType)
                _reportOutcome.value = MainViewModel.ReportOutcome(requestId, result.toStatusMessage(), blockUndo)
            }
        return requestId
    }

    fun showOperatorReport(blockUndos: List<BlocklistRepository.BlockUndo> = emptyList()) {
        _operatorReport.value = MainViewModel.OperatorReport(blockUndos)
    }

    /** Takes back the blocks the open sheet names. The sheet stays, since the report is still theirs to make. */
    fun undoOperatorReportBlock() {
        val undos = _operatorReport.value?.blockUndos.orEmpty()
        undoSelection(MainViewModel.SelectionOutcome(done = 0, blockUndos = undos))
    }

    fun dismissOperatorReport() {
        _operatorReport.value = null
    }

    fun clearReportOutcome() {
        _reportOutcome.value = null
    }

    fun clearReportOutcome(shown: MainViewModel.ReportOutcome) {
        _reportOutcome.compareAndSet(shown, null)
    }

    fun scheduleNotSpam(
        number: String,
        description: String = appContext.getString(R.string.desc_reported_not_spam),
    ): Long {
        val requestId = ++notSpamRequests
        val key = repo.normalizeNumber(number)
        pendingNotSpam.remove(key)?.job?.cancel()
        val job =
            scope.launch(actionFailed) {
                delay(NOT_SPAM_UNDO_WINDOW_MS)
                if (pendingNotSpam[key]?.requestId == requestId) pendingNotSpam.remove(key)
                manageBlocklist.addToWhitelist(number, description)
                val result = CommunityContributor.reportNotSpam(appContext, repo.senderPhoneNumber(number))
                _notSpamOutcome.value = MainViewModel.NotSpamOutcome(requestId, result)
            }
        pendingNotSpam[key] = HeldNotSpam(requestId, number, description, job)
        return requestId
    }

    fun undoNotSpam(requestId: Long) {
        val held = pendingNotSpam.entries.firstOrNull { it.value.requestId == requestId } ?: return
        held.value.job.cancel()
        pendingNotSpam.remove(held.key)
    }

    fun flushPendingNotSpam() {
        val held = pendingNotSpam.values.toList()
        pendingNotSpam.clear()
        for (hold in held) {
            hold.job.cancel()
            appScope.launch(Dispatchers.Main + actionFailed) {
                manageBlocklist.addToWhitelist(hold.number, hold.description)
                CommunityContributor.reportNotSpam(appContext, repo.senderPhoneNumber(hold.number))
            }
        }
    }

    fun clearNotSpamOutcome() {
        _notSpamOutcome.value = null
    }

    fun clearNotSpamOutcome(shown: MainViewModel.NotSpamOutcome) {
        _notSpamOutcome.compareAndSet(shown, null)
    }

    private fun pickedNumbers(
        numbers: Collection<String>,
        blocking: Boolean,
    ): List<String> {
        val distinct = numbers.filter { repo.senderPhoneNumber(it).isNotBlank() }.distinctBy { repo.senderPhoneNumber(it) }
        if (!blocking) return distinct
        val (emergency, rest) = distinct.partition { EmergencyNumberFloor.isProtected(it) }
        if (emergency.isNotEmpty()) {
            Toast.makeText(appContext, appContext.getString(R.string.emergency_number_block_refused), Toast.LENGTH_LONG).show()
        }
        return rest
    }

    private suspend fun <T> pickedNumbersJob(work: suspend () -> T): T = scope.async { pickedNumbersLock.withLock { work() } }.await()

    private suspend fun blockPicked(
        number: String,
        type: String,
        description: String,
    ): BlocklistRepository.BlockUndo? =
        try {
            repo.blockNumberUndoable(number, type, description)?.also { BlockedCallEnder.afterBlock(appContext, number) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(MAIN_VIEW_MODEL_TAG, "Blocking a picked number failed", e)
            null
        }

    suspend fun blockPickedNumbers(
        numbers: Collection<String>,
        description: String,
    ): MainViewModel.SelectionOutcome =
        pickedNumbersJob {
            val undos = mutableListOf<BlocklistRepository.BlockUndo>()
            var failed = 0
            for (number in pickedNumbers(numbers, blocking = true)) {
                val undo = blockPicked(number, "spam", description)
                if (undo == null) failed++ else undos += undo
            }
            MainViewModel.SelectionOutcome(done = undos.size, failed = failed, blockUndos = undos)
        }

    suspend fun reportPickedNumbers(numbers: Collection<String>): MainViewModel.SelectionOutcome =
        pickedNumbersJob {
            val undos = mutableListOf<BlocklistRepository.BlockUndo>()
            var done = 0
            var already = 0
            var failed = 0
            val blockedFromReport = appContext.getString(R.string.detail_blocked_from_report)
            val toOperator = OperatorReporting.appliesTo(appContext)
            for (number in pickedNumbers(numbers, blocking = true)) {
                val normalized = repo.normalizeNumber(number)
                val blockedHere = repo.lookupForms(normalized).any { repo.observeNumber(it).first()?.isUserBlocked == true }
                if (!blockedHere) blockPicked(number, "spam", blockedFromReport)?.let { undos += it }
                if (toOperator) continue
                val result = CommunityContributor.contribute(appContext, normalized, "spam")
                when {
                    result.outcome == CommunityContributor.ContributeOutcome.ALREADY_SUBMITTED -> already++
                    result.success || result.outcome == CommunityContributor.ContributeOutcome.QUEUED -> done++
                    else -> failed++
                }
            }
            if (toOperator) {
                // The sheet says what happened and holds the Undo, so there's no snackbar to add.
                showOperatorReport(undos)
                MainViewModel.SelectionOutcome(done = 0)
            } else {
                MainViewModel.SelectionOutcome(done = done, alreadyReported = already, failed = failed, blockUndos = undos)
            }
        }

    fun markPickedNotSpam(numbers: Collection<String>): MainViewModel.SelectionOutcome {
        val description = appContext.getString(R.string.desc_reported_not_spam)
        val requests = pickedNumbers(numbers, blocking = false).map { scheduleNotSpam(it, description) }
        return MainViewModel.SelectionOutcome(done = requests.size, notSpamRequests = requests)
    }

    fun undoSelection(outcome: MainViewModel.SelectionOutcome) {
        outcome.notSpamRequests.forEach(::undoNotSpam)
        if (outcome.blockUndos.isEmpty()) return
        launchUndoAction(scope, actionFailed, appContext, "a batch of blocks") {
            pickedNumbersLock.withLock { outcome.blockUndos.asReversed().forEach { repo.undoBlock(it) } }
        }
    }

    fun correctReport(number: String) {
        scope.launch(actionFailed) {
            _contributeResult.value = CommunityContributor.reportNotSpam(appContext, number).toStatusMessage()
        }
    }

    suspend fun falsePositiveReportText(
        number: String,
        result: SpamCheckResult,
    ): String {
        val database = repo.readAcceptedSpamFeedMetadata()
        return FalsePositiveReport.text(
            number = repo.normalizeNumber(number),
            result = result,
            appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            databaseVersion = database.version,
            databaseUpdated = database.updated,
        )
    }

    fun contributeMessage(result: CommunityContributor.ContributeResult): String = result.toStatusMessage().text

    private fun CommunityContributor.ContributeResult.toStatusMessage(): StatusMessage {
        val text =
            when (outcome) {
                CommunityContributor.ContributeOutcome.REPORTED_SPAM -> {
                    appContext.getString(R.string.contribute_reported_spam)
                }

                CommunityContributor.ContributeOutcome.REPORTED_NOT_SPAM -> {
                    appContext.getString(R.string.contribute_reported_not_spam)
                }

                CommunityContributor.ContributeOutcome.INVALID_NUMBER -> {
                    appContext.getString(R.string.contribute_invalid_number)
                }

                CommunityContributor.ContributeOutcome.RATE_LIMITED -> {
                    rateLimitedMessage(appContext.resources, retryAfterSeconds)
                }

                CommunityContributor.ContributeOutcome.SERVER_ERROR -> {
                    appContext.getString(R.string.contribute_server_error)
                }

                CommunityContributor.ContributeOutcome.NETWORK_ERROR -> {
                    appContext.getString(R.string.contribute_network_error)
                }

                CommunityContributor.ContributeOutcome.ALREADY_SUBMITTED -> {
                    appContext.getString(R.string.contribute_already_submitted)
                }

                CommunityContributor.ContributeOutcome.QUEUED -> {
                    appContext.getString(R.string.contribute_queued)
                }

                CommunityContributor.ContributeOutcome.OFFLINE_MODE -> {
                    appContext.getString(R.string.contribute_offline_mode)
                }

                CommunityContributor.ContributeOutcome.OPERATOR_ROUTE -> {
                    appContext.getString(R.string.operator_report_not_sent)
                }
            }
        return StatusMessage(text, success)
    }

    fun shareAsSpam(
        number: String,
        reason: String = "",
    ) {
        SpamSharer.share(appContext, number, reason)
    }
}
