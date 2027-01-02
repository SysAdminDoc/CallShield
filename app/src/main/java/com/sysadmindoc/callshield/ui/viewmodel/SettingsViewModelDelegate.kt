package com.sysadmindoc.callshield.ui.viewmodel

import android.content.Context
import android.os.Build
import com.sysadmindoc.callshield.CallShieldApp
import com.sysadmindoc.callshield.data.AppUpdateState
import com.sysadmindoc.callshield.data.CallCategory
import com.sysadmindoc.callshield.data.CallbackDetector
import com.sysadmindoc.callshield.data.CategoryCallAction
import com.sysadmindoc.callshield.data.ContactGroup
import com.sysadmindoc.callshield.data.ContactGroupCatalog
import com.sysadmindoc.callshield.data.HardBlockStyle
import com.sysadmindoc.callshield.data.MessageCapabilitySource
import com.sysadmindoc.callshield.data.MessageCapabilityStatus
import com.sysadmindoc.callshield.data.NotificationScreeningSources
import com.sysadmindoc.callshield.data.RegulatoryPrefix
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.repository.DB_PREFIX_MIN_MATCHES_DEFAULT
import com.sysadmindoc.callshield.service.AnswerHangUpController
import com.sysadmindoc.callshield.service.AppUpdateWorker
import com.sysadmindoc.callshield.service.EmergencyAlertStatus
import com.sysadmindoc.callshield.ui.UndoableRemoval
import com.sysadmindoc.callshield.ui.theme.AppThemeMode
import com.sysadmindoc.callshield.ui.theme.syncApplicationNightMode
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Suppress("TooManyFunctions")
internal class SettingsViewModelDelegate(
    private val appContext: Context,
    private val repo: SpamRepository,
    private val scope: CoroutineScope,
    private val actionFailed: CoroutineExceptionHandler,
) {
    val appTheme =
        repo.appTheme
            .map(AppThemeMode::fromStorage)
            .screenState(scope, AppThemeMode.fromStorage(repo.cachedAppTheme()))
    val blockCallsEnabled = repo.blockCallsEnabled.screenState(scope, true)
    val blockSmsEnabled = repo.blockSmsEnabled.screenState(scope, true)
    val blockUnknownEnabled = repo.blockUnknownEnabled.screenState(scope, false)
    val stirShakenEnabled = repo.stirShakenEnabled.screenState(scope, true)
    val stirTrustedAllowEnabled = repo.stirTrustedAllowEnabled.screenState(scope, true)
    val contactVerifyWarningEnabled = repo.contactVerifyWarningEnabled.screenState(scope, true)
    val autoMuteLowConfidenceEnabled = repo.autoMuteLowConfidenceEnabled.screenState(scope, false)
    val neighborSpoofEnabled = repo.neighborSpoofEnabled.screenState(scope, true)
    val heuristicsEnabled = repo.heuristicsEnabled.screenState(scope, true)
    val smsContentEnabled = repo.smsContentEnabled.screenState(scope, true)
    val smsBurstEnabled = repo.smsBurstEnabled.screenState(scope, true)
    val urlStripQueryEnabled = repo.urlStripQueryEnabled.screenState(scope, true)
    val remoteUrlLookupEnabled = repo.remoteUrlLookupEnabled.screenState(scope, false)
    val strictOfflineEnabled = repo.strictOfflineEnabled.screenState(scope, false)
    val messengerCallsOff = repo.messengerCallsOff.screenState(scope, emptySet())
    val messengerCallDefaults = repo.messengerCallDefaults.screenState(scope, emptyMap())
    val twoGCallNotice = repo.twoGCallNotice.screenState(scope, false)
    val emergencyAlertStatus = repo.emergencyAlertStatus.screenState(scope, false)
    val hideCodesDuringCalls = repo.hideCodesDuringCalls.screenState(scope, false)
    val listenerAccessEverGranted = repo.listenerAccessEverGranted.screenState(scope, false)
    val liveCallerEnrichmentEnabled = repo.liveCallerEnrichmentEnabled.screenState(scope, false)
    val phoneBlockLookupEnabled = repo.phoneBlockLookupEnabled.screenState(scope, false)
    val contactWhitelistEnabled = repo.contactWhitelistEnabled.screenState(scope, true)
    val contactsOnlyEnabled = repo.contactsOnlyEnabled.screenState(scope, false)
    val selectedContactGroups = repo.selectedContactGroups.screenState(scope, emptySet())
    val outgoingRiskWarningEnabled = repo.outgoingRiskWarningEnabled.screenState(scope, false)
    val outgoingCallHoldEnabled = repo.outgoingCallHoldEnabled.screenState(scope, false)
    val remoteControlAppWarningEnabled = repo.remoteControlAppWarningEnabled.screenState(scope, true)

    private val _contactGroups = MutableStateFlow<List<ContactGroup>>(emptyList())
    val contactGroups: StateFlow<List<ContactGroup>> = _contactGroups
    private val _contactGroupsLoading = MutableStateFlow(false)
    val contactGroupsLoading: StateFlow<Boolean> = _contactGroupsLoading

    val regionBlockEnabled = repo.regionBlockEnabled.screenState(scope, false)
    val enabledRegulatoryPrefixes = repo.enabledRegulatoryPrefixes.screenState(scope, emptySet())
    val meetingModeEnabled = repo.meetingModeEnabled.screenState(scope, false)
    val meetingModeApps = repo.meetingModeApps.screenState(scope, emptySet())
    val meetingModeCalendar = repo.meetingModeCalendar.screenState(scope, false)
    val allowedRegions = repo.allowedRegions.screenState(scope, emptySet())
    val blockInternationalEnabled = repo.blockInternationalEnabled.screenState(scope, false)
    val internationalAllowed = repo.internationalAllowed.screenState(scope, emptySet())
    val cnapBlockPatterns = repo.cnapBlockPatterns.screenState(scope, emptySet())
    val categoryCallActions = repo.categoryCallActions.screenState(scope, emptyMap())
    val dbPrefixExpansionEnabled = repo.dbPrefixExpansionEnabled.screenState(scope, false)
    val dbPrefixMinMatches = repo.dbPrefixMinMatches.screenState(scope, DB_PREFIX_MIN_MATCHES_DEFAULT)
    val aggressiveModeEnabled = repo.aggressiveModeEnabled.screenState(scope, false)
    val answeredCallerTrustEnabled = repo.answeredCallerTrustEnabled.screenState(scope, true)
    val answeredCallerThreshold =
        repo.answeredCallerThreshold.screenState(scope, CallbackDetector.DEFAULT_ANSWERED_CALLER_THRESHOLD)
    val answeredCallerWindowDays =
        repo.answeredCallerWindowDays.screenState(scope, CallbackDetector.DEFAULT_ANSWERED_CALLER_WINDOW_DAYS)
    val emergencyCallbackGraceEnabled = repo.emergencyCallbackGraceEnabled.screenState(scope, true)
    val emergencyCallbackWindowMinutes =
        repo.emergencyCallbackWindowMinutes.screenState(scope, CallbackDetector.DEFAULT_EMERGENCY_CALLBACK_WINDOW_MINUTES)
    val timeBlockEnabled = repo.timeBlockEnabled.screenState(scope, false)
    val timeBlockStart = repo.timeBlockStart.screenState(scope, 22)
    val timeBlockEnd = repo.timeBlockEnd.screenState(scope, 7)
    val freqEscalationEnabled = repo.freqEscalationEnabled.screenState(scope, true)
    val freqThreshold = repo.freqThreshold.screenState(scope, 3)
    val autoCleanupEnabled = repo.autoCleanupEnabled.screenState(scope, false)
    val cleanupDays = repo.cleanupDays.screenState(scope, 30)
    val appUpdateChecksEnabled = repo.appUpdateChecksEnabled.screenState(scope, false)
    val appUpdateState = repo.appUpdateState.screenState(scope, AppUpdateState())
    val mlScorerEnabled = repo.mlScorerEnabled.screenState(scope, true)
    val rcsFilterEnabled = repo.rcsFilterEnabled.screenState(scope, true)
    val smsMessageCapabilityStatus =
        repo.smsMessageCapabilityStatus.screenState(
            scope,
            MessageCapabilityStatus.notObserved(MessageCapabilitySource.SMS_BROADCAST, Build.VERSION.SDK_INT),
        )
    val notificationMessageCapabilityStatus =
        repo.notificationMessageCapabilityStatus.screenState(
            scope,
            MessageCapabilityStatus.notObserved(MessageCapabilitySource.NOTIFICATION_LISTENER, Build.VERSION.SDK_INT),
        )
    val postCallScreenEnabled = repo.postCallScreenEnabled.screenState(scope, false)
    val notificationScreeningPackages =
        repo.notificationScreeningPackages.screenState(scope, NotificationScreeningSources.defaultEnabledPackages)
    val silentVoicemailEnabled = repo.silentVoicemailEnabled.screenState(scope, false)
    val answerHangUpEnabled = repo.answerHangUpEnabled.screenState(scope, false)
    val hangUpDelaySeconds = repo.hangUpDelaySeconds.screenState(scope, AnswerHangUpController.DEFAULT_DELAY_SECONDS)
    val hardBlockStyle = repo.hardBlockStyle.screenState(scope, HardBlockStyle.REJECT)
    val pushAlertEnabled = repo.pushAlertEnabled.screenState(scope, true)
    val appReleaseNotice = repo.appReleaseNotice.screenState(scope, null)
    val pushAlertDisabledPackages = repo.pushAlertDisabledPackages.screenState(scope, emptySet())

    /** At startup: the stored theme and post-call choice go into the caches read before the first frame. */
    suspend fun applySavedAppearance() {
        val persistedTheme = AppThemeMode.fromStorage(repo.appTheme.first())
        repo.cacheAppTheme(persistedTheme.storageValue)
        repo.cachePostCallScreenEnabled(repo.postCallScreenEnabled.first())
        syncApplicationNightMode(appContext, persistedTheme)
    }

    fun setAppTheme(theme: AppThemeMode) =
        scope.launch(actionFailed) {
            repo.setAppTheme(theme.storageValue)
            syncApplicationNightMode(appContext, theme)
        }

    fun setAppUpdateChecks(enabled: Boolean) {
        scope.launch(actionFailed) {
            repo.setAppUpdateChecksEnabled(enabled)
            if (enabled) {
                AppUpdateWorker.schedule(appContext)
                AppUpdateWorker.checkNow(appContext)
            } else {
                AppUpdateWorker.cancel(appContext)
            }
        }
    }

    fun checkForAppUpdate() {
        if (appUpdateChecksEnabled.value && !strictOfflineEnabled.value) AppUpdateWorker.checkNow(appContext)
    }

    fun setBlockUnknown(v: Boolean) = scope.launch(actionFailed) { repo.setBlockUnknown(v) }

    fun setStirShaken(v: Boolean) = scope.launch(actionFailed) { repo.setStirShaken(v) }

    fun setStirTrustedAllow(v: Boolean) = scope.launch(actionFailed) { repo.setStirTrustedAllow(v) }

    fun setContactVerifyWarning(v: Boolean) = scope.launch(actionFailed) { repo.setContactVerifyWarning(v) }

    fun setAutoMuteLowConfidence(v: Boolean) = scope.launch(actionFailed) { repo.setAutoMuteLowConfidence(v) }

    fun setNeighborSpoof(v: Boolean) = scope.launch(actionFailed) { repo.setNeighborSpoof(v) }

    fun setHeuristics(v: Boolean) = scope.launch(actionFailed) { repo.setHeuristics(v) }

    fun setSmsBurst(v: Boolean) = scope.launch(actionFailed) { repo.setSmsBurst(v) }

    fun setUrlStripQuery(v: Boolean) = scope.launch(actionFailed) { repo.setUrlStripQuery(v) }

    fun setRemoteUrlLookup(v: Boolean) = scope.launch(actionFailed) { repo.setRemoteUrlLookup(v) }

    fun setStrictOffline(v: Boolean) = scope.launch(actionFailed) { repo.setStrictOffline(v) }

    fun setMessengerCallEnabled(
        packageName: String,
        enabled: Boolean,
    ) = scope.launch(actionFailed) { repo.setMessengerCallEnabled(packageName, enabled) }

    fun setMessengerCallDefault(
        number: String,
        packageName: String?,
    ) = scope.launch(actionFailed) { repo.setMessengerCallDefault(number, packageName) }

    fun messengerCallKey(number: String): String = repo.normalizeNumber(number)

    fun setTwoGCallNotice(v: Boolean) = scope.launch(actionFailed) { repo.setTwoGCallNotice(v) }

    fun setEmergencyAlertStatus(v: Boolean) =
        scope.launch(actionFailed) {
            repo.setEmergencyAlertStatus(v)
            withContext(Dispatchers.IO) {
                if (v) EmergencyAlertStatus.turnedOn(appContext) else EmergencyAlertStatus.turnedOff(appContext)
            }
        }

    fun setHideCodesDuringCalls(v: Boolean) = scope.launch(actionFailed) { repo.setHideCodesDuringCalls(v) }

    fun setLiveCallerEnrichment(v: Boolean) = scope.launch(actionFailed) { repo.setLiveCallerEnrichment(v) }

    fun setPhoneBlockLookup(v: Boolean) = scope.launch(actionFailed) { repo.setPhoneBlockLookup(v) }

    fun setContactWhitelist(v: Boolean) = scope.launch(actionFailed) { repo.setContactWhitelist(v) }

    fun setContactsOnly(v: Boolean) = scope.launch(actionFailed) { repo.setContactsOnly(v) }

    fun setOutgoingRiskWarning(enabled: Boolean) = scope.launch(actionFailed) { repo.setOutgoingRiskWarning(enabled) }

    fun setOutgoingCallHold(enabled: Boolean) = scope.launch(actionFailed) { repo.setOutgoingCallHold(enabled) }

    fun setRemoteControlAppWarning(enabled: Boolean) = scope.launch(actionFailed) { repo.setRemoteControlAppWarning(enabled) }

    fun setRegulatoryPrefix(
        prefix: RegulatoryPrefix,
        enabled: Boolean,
    ) = scope.launch(actionFailed) { repo.setRegulatoryPrefix(prefix, enabled) }

    fun setMeetingMode(enabled: Boolean) = scope.launch(actionFailed) { repo.setMeetingMode(enabled) }

    fun setMeetingModeCalendar(enabled: Boolean) = scope.launch(actionFailed) { repo.setMeetingModeCalendar(enabled) }

    fun setMeetingModeApp(
        packageName: String,
        selected: Boolean,
    ) = scope.launch(actionFailed) { repo.setMeetingModeApp(packageName, selected) }

    fun refreshContactGroups() {
        scope.launch(actionFailed) {
            (appContext.applicationContext as? CallShieldApp)?.ensureContactsObserver()
            SpamHeuristics.clearContactCache()
            _contactGroupsLoading.value = true
            try {
                val groups =
                    withContext(Dispatchers.IO) {
                        ContactGroupCatalog.loadGroups(appContext)
                    }
                val selectedKeys = repo.selectedContactGroups.first()
                val migratedKeys = ContactGroupCatalog.migrateSelectedKeys(groups, selectedKeys)
                if (migratedKeys != selectedKeys) {
                    repo.setSelectedContactGroups(migratedKeys)
                    SpamHeuristics.clearContactCache()
                }
                _contactGroups.value = groups
            } finally {
                _contactGroupsLoading.value = false
            }
        }
    }

    fun saveRegionAndCnapRules(
        regionBlockEnabled: Boolean,
        allowedRegions: Set<String>,
        cnapBlockPatterns: Set<String>,
    ) = scope.launch(actionFailed) {
        repo.setAllowedRegions(allowedRegions)
        repo.setRegionBlock(regionBlockEnabled && allowedRegions.isNotEmpty())
        repo.setCnapBlockPatterns(cnapBlockPatterns)
    }

    fun setBlockInternational(v: Boolean) = scope.launch(actionFailed) { repo.setBlockInternational(v) }

    fun setInternationalAllowed(countries: Set<String>) = scope.launch(actionFailed) { repo.setInternationalAllowed(countries) }

    fun setCategoryCallAction(
        category: CallCategory,
        action: CategoryCallAction,
    ) = scope.launch(actionFailed) { repo.setCategoryCallAction(category, action) }

    fun setDbPrefixExpansion(v: Boolean) = scope.launch(actionFailed) { repo.setDbPrefixExpansion(v) }

    fun setDbPrefixMinMatches(v: Int) = scope.launch(actionFailed) { repo.setDbPrefixMinMatches(v) }

    fun setAggressiveMode(v: Boolean) = scope.launch(actionFailed) { repo.setAggressiveMode(v) }

    fun setAnsweredCallerTrust(v: Boolean) = scope.launch(actionFailed) { repo.setAnsweredCallerTrust(v) }

    fun setAnsweredCallerThreshold(v: Int) = scope.launch(actionFailed) { repo.setAnsweredCallerThreshold(v) }

    fun setFreqThreshold(v: Int) = scope.launch(actionFailed) { repo.setFreqThreshold(v) }

    fun setAnsweredCallerWindowDays(v: Int) = scope.launch(actionFailed) { repo.setAnsweredCallerWindowDays(v) }

    fun setEmergencyCallbackGrace(v: Boolean) = scope.launch(actionFailed) { repo.setEmergencyCallbackGrace(v) }

    fun setEmergencyCallbackWindowMinutes(v: Int) = scope.launch(actionFailed) { repo.setEmergencyCallbackWindowMinutes(v) }

    fun setTimeBlock(v: Boolean) = scope.launch(actionFailed) { repo.setTimeBlock(v) }

    fun setTimeBlockStart(h: Int) = scope.launch(actionFailed) { repo.setTimeBlockStart(h) }

    fun setTimeBlockEnd(h: Int) = scope.launch(actionFailed) { repo.setTimeBlockEnd(h) }

    fun setFreqEscalation(v: Boolean) = scope.launch(actionFailed) { repo.setFreqEscalation(v) }

    fun setAutoCleanup(v: Boolean) = scope.launch(actionFailed) { repo.setAutoCleanup(v) }

    fun setCleanupDays(d: Int) = scope.launch(actionFailed) { repo.setCleanupDays(d) }

    fun setMlScorer(v: Boolean) = scope.launch(actionFailed) { repo.setMlScorer(v) }

    fun setRcsFilter(v: Boolean) = scope.launch(actionFailed) { repo.setRcsFilter(v) }

    fun setPostCallScreen(v: Boolean) = scope.launch(actionFailed) { repo.setPostCallScreen(v) }

    fun setNotificationScreeningPackage(
        packageName: String,
        enabled: Boolean,
    ) = scope.launch(actionFailed) { repo.setNotificationScreeningPackage(packageName, enabled) }

    /** Puts the picker back to its defaults; [onReset] gets the Undo when it held choices of its own. */
    fun resetNotificationScreeningPackages(onReset: (UndoableRemoval) -> Unit) = resetWithUndo(onReset, { repo.resetNotificationScreeningPackages() }) { repo.restoreNotificationScreeningPackages(it) }

    fun setSilentVoicemail(v: Boolean) = scope.launch(actionFailed) { repo.setSilentVoicemail(v) }

    fun setAnswerHangUpEnabled(v: Boolean) = scope.launch(actionFailed) { repo.setAnswerHangUpEnabled(v) }

    fun setHangUpDelaySeconds(seconds: Int) = scope.launch(actionFailed) { repo.setHangUpDelaySeconds(seconds) }

    fun setHardBlockStyle(style: HardBlockStyle) = scope.launch(actionFailed) { repo.setHardBlockStyle(style) }

    fun setPushAlert(v: Boolean) = scope.launch(actionFailed) { repo.setPushAlert(v) }

    fun dismissAppReleaseNotice(versionCode: Int) = scope.launch(actionFailed) { repo.dismissAppReleaseNotice(versionCode) }

    fun setPushAlertPackageAllowed(
        pkg: String,
        allowed: Boolean,
    ) {
        scope.launch(actionFailed) { repo.togglePushAlertPackage(pkg, allowed) }
    }

    /** Allows every app again; [onReset] gets the Undo when some were off. */
    fun resetPushAlertPackages(onReset: (UndoableRemoval) -> Unit) = resetWithUndo(onReset, { repo.resetPushAlertPackages() }) { repo.restorePushAlertPackages(it) }

    private fun resetWithUndo(
        onReset: (UndoableRemoval) -> Unit,
        reset: suspend () -> Set<String>?,
        restore: suspend (Set<String>) -> Unit,
    ) = scope.launch(actionFailed) {
        val before = reset() ?: return@launch
        onReset(UndoableRemoval(undo = { scope.launch(actionFailed) { restore(before) } }, settle = {}))
    }
}
