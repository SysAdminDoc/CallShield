package com.sysadmindoc.callshield.ui.viewmodel

import android.content.Context
import android.util.Log
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.remote.StrictOffline
import com.sysadmindoc.callshield.service.HotListSyncWorker
import com.sysadmindoc.callshield.service.ProtectionHold
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/** First-run setup: whether it's done, going through it again, and what finishing it starts. */
internal class OnboardingViewModelDelegate(
    private val appContext: Context,
    private val repo: SpamRepository,
    private val syncDelegate: SyncViewModelDelegate,
    private val scope: CoroutineScope,
    private val actionFailed: CoroutineExceptionHandler,
) {
    val onboardingDone: StateFlow<Boolean?> =
        repo.onboardingDone
            .catch { e ->
                Log.e(MAIN_VIEW_MODEL_TAG, "Screen data failed", e)
                emit(true)
            }.screenState(scope, null)

    private val _reviewingSetup = MutableStateFlow(false)
    val reviewingSetup: StateFlow<Boolean> = _reviewingSetup.asStateFlow()

    /**
     * Finishes setup. [stayOffline] is the choice on its last step, saved and
     * followed before the first sync starts, so nothing goes out for someone
     * who picks it (#62). The workers wait for setup too. [callsOnly] is set
     * when SMS was refused: text checks go off instead of asking for it on Home.
     */
    fun completeOnboarding(
        stayOffline: Boolean,
        callsOnly: Boolean,
    ) {
        _reviewingSetup.value = false
        scope.launch(actionFailed) {
            if (repo.isStrictOffline() != stayOffline) repo.setStrictOffline(stayOffline)
            // The app follows the stored switch a moment later; the sync below can't wait for that.
            StrictOffline.set(stayOffline)
            // Setup run again during a stranger's call waits for it to be over, like the switch itself.
            if (callsOnly) ProtectionHold.setSwitch(appContext, ProtectionHold.Switch.BLOCK_SMS, false, repo)
            repo.setOnboardingDone(true)
            // The first sync. Offline, it loads the list that came with the app into an empty database.
            syncDelegate.sync(showProgress = true)
            if (!stayOffline) HotListSyncWorker.syncNow(appContext)
        }
    }

    fun restartOnboarding() {
        _reviewingSetup.value = true
    }

    fun leaveSetupReview() {
        _reviewingSetup.value = false
    }
}
