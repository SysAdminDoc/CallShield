package com.sysadmindoc.callshield.ui.viewmodel

import android.content.Context
import android.util.Log
import android.widget.Toast
import com.sysadmindoc.callshield.data.BlockingProfiles
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy
import com.sysadmindoc.callshield.data.ExpectingCall
import com.sysadmindoc.callshield.data.LockScreenCallSettings
import com.sysadmindoc.callshield.data.SeniorCareSettings
import com.sysadmindoc.callshield.data.SettingsPin
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.service.ExpectingCallController
import com.sysadmindoc.callshield.service.ProtectionHold
import com.sysadmindoc.callshield.service.senior.MissedCallReminders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Suppress("TooManyFunctions")
internal class CaregiverViewModelDelegate(
    private val appContext: Context,
    private val repo: SpamRepository,
    private val scope: CoroutineScope,
    private val actionFailed: CoroutineExceptionHandler,
) {
    val protectionHold: StateFlow<ProtectionHold.Pending> = ProtectionHold.pending(appContext)
    val seniorCare = repo.seniorCare.screenState(scope, SeniorCareSettings())

    val hidesBlockButtons: StateFlow<Boolean?> =
        repo.seniorCare
            .map<SeniorCareSettings, Boolean?> { it.hidesBlockButtons }
            .catch { e ->
                Log.e(MAIN_VIEW_MODEL_TAG, "Senior care read failed", e)
                emit(false)
            }.screenState(scope, null)

    val callTimeLimit = repo.callTimeLimitSettings.screenState(scope, CallTimeLimitPolicy.Settings())
    val lockScreenCall = repo.lockScreenCall.screenState(scope, LockScreenCallSettings())
    val expectingCallUntil = repo.expectingCallUntil.screenState(scope, 0L)

    // Settings PIN (caregiver lock). Null until the private store has been read,
    // so Settings never flashes open before the PIN asks, and the PIN never
    // flashes up on a phone without one.
    val settingsPinSet: StateFlow<Boolean?> = repo.settingsPinSet.screenState<Boolean?>(scope, null)
    private val _settingsUnlocked = MutableStateFlow(false)
    val settingsUnlocked: StateFlow<Boolean> = _settingsUnlocked

    val activeProfile: StateFlow<BlockingProfiles.Profile?> =
        repo.activeProfileName
            .map { name -> name?.let { runCatching { BlockingProfiles.Profile.valueOf(it) }.getOrNull() } }
            .screenState(scope, null)

    fun setBlockCalls(v: Boolean) = setHeldSwitch(ProtectionHold.Switch.BLOCK_CALLS, v)

    fun setBlockSms(v: Boolean) = setHeldSwitch(ProtectionHold.Switch.BLOCK_SMS, v)

    fun setSmsContent(v: Boolean) = setHeldSwitch(ProtectionHold.Switch.SMS_CONTENT, v)

    fun setSelectedContactGroups(groupKeys: Set<String>) =
        scope.launch(actionFailed) {
            announceHold(ProtectionHold.setContactGroups(appContext, groupKeys, repo))
        }

    private fun setHeldSwitch(
        switch: ProtectionHold.Switch,
        enabled: Boolean,
    ) = scope.launch(actionFailed) {
        announceHold(ProtectionHold.setSwitch(appContext, switch, enabled, repo))
    }

    private suspend fun announceHold(outcome: ProtectionHold.Outcome) {
        if (outcome !is ProtectionHold.Outcome.Held) return
        withContext(Dispatchers.Main.immediate) {
            Toast.makeText(appContext, ProtectionHold.heldNotice(appContext, outcome.releaseAt), Toast.LENGTH_LONG).show()
        }
    }

    fun setSeniorCare(enabled: Boolean) = scope.launch(actionFailed) { repo.setSeniorCareEnabled(enabled) }

    fun updateSeniorCare(change: (SeniorCareSettings) -> SeniorCareSettings) = scope.launch(actionFailed) { repo.updateSeniorCare(change) }

    /** Recent calls is on the screen, which can end missed-call reminders (#78). */
    fun recentCallsOpened() = scope.launch(actionFailed) { MissedCallReminders.callsLookedAt(appContext) }

    fun setCallTimeLimitEnabled(v: Boolean) = scope.launch(actionFailed) { repo.setCallTimeLimitEnabled(v) }

    fun setCallTimeLimitMinutes(minutes: Int) = scope.launch(actionFailed) { repo.setCallTimeLimitMinutes(minutes) }

    fun setCallTimeLimitScope(scopeSetting: CallTimeLimitPolicy.Scope) = scope.launch(actionFailed) { repo.setCallTimeLimitScope(scopeSetting) }

    fun setCallTimeLimitStrictUnknown(v: Boolean) = scope.launch(actionFailed) { repo.setCallTimeLimitStrictUnknown(v) }

    fun setOutgoingRingTimeout(v: Boolean) = scope.launch(actionFailed) { repo.setOutgoingRingTimeout(v) }

    fun setOutgoingRingTimeoutSeconds(seconds: Int) = scope.launch(actionFailed) { repo.setOutgoingRingTimeoutSeconds(seconds) }

    fun setTrustedPerson(person: CallTimeLimitPolicy.TrustedPerson?) = scope.launch(actionFailed) { repo.setTrustedPerson(person) }

    fun setLockScreenCallEnabled(v: Boolean) = updateLockScreenCall { it.copy(enabled = v) }

    fun updateLockScreenCall(change: (LockScreenCallSettings) -> LockScreenCallSettings) = scope.launch(actionFailed) { repo.updateLockScreenCall(change) }

    fun unlockSettings() {
        _settingsUnlocked.value = true
    }

    fun lockSettings() {
        _settingsUnlocked.value = false
    }

    suspend fun isSettingsPinSet(): Boolean =
        try {
            repo.settingsPinSet.first()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(MAIN_VIEW_MODEL_TAG, "Couldn't read the Settings PIN", e)
            false
        }

    suspend fun blockNeedsPin(numbers: Collection<String>): Boolean =
        try {
            repo.blockNeedsPin(numbers)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(MAIN_VIEW_MODEL_TAG, "Couldn't check whether a block needs the Settings PIN", e)
            false
        }

    suspend fun checkSettingsPin(pin: String): SettingsPin.Check = repo.checkSettingsPin(pin)

    suspend fun settingsPinLockedUntil(): Long = repo.settingsPinLockedUntil()

    fun setSettingsPin(pin: String) =
        scope.launch(actionFailed) {
            _settingsUnlocked.value = true
            repo.setSettingsPin(pin)
        }

    fun removeSettingsPin(onRemoved: (String) -> Unit) =
        scope.launch(actionFailed) {
            repo.removeSettingsPin()?.let(onRemoved)
        }

    fun restoreSettingsPin(storedHash: String) =
        scope.launch(actionFailed) {
            _settingsUnlocked.value = true
            repo.restoreSettingsPin(storedHash)
        }

    fun startExpectingCall(length: ExpectingCall.Length) =
        scope.launch(actionFailed) {
            ExpectingCallController.start(appContext, repo, length)
        }

    fun endExpectingCall() =
        scope.launch(actionFailed) {
            ExpectingCallController.end(appContext, repo)
        }

    suspend fun applyProfile(profile: BlockingProfiles.Profile): BlockingProfiles.Snapshot = applyProfileHeld(profile).previous

    suspend fun applyProfileHeld(profile: BlockingProfiles.Profile): ProtectionHold.Replaced = BlockingProfiles.apply(appContext, profile).also { announceHold(it.outcome) }

    suspend fun undoProfile(snapshot: BlockingProfiles.Snapshot) {
        announceHold(BlockingProfiles.restore(appContext, snapshot))
    }

    suspend fun profileWeakens(profile: BlockingProfiles.Profile): Boolean =
        try {
            val saved =
                BlockingProfiles.Settings(
                    blockCalls = repo.blockCallsEnabled.first(),
                    analyzeSms = repo.blockSmsEnabled.first(),
                    blockHidden = repo.blockUnknownEnabled.first(),
                    aggressive = repo.aggressiveModeEnabled.first(),
                    quietHours = repo.timeBlockEnabled.first(),
                    contactsOnly = repo.contactsOnlyEnabled.first(),
                )
            BlockingProfiles.weakens(saved, profile.settings)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(MAIN_VIEW_MODEL_TAG, "Couldn't read the saved protection switches", e)
            true
        }
}
