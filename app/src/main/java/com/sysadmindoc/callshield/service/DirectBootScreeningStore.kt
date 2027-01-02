package com.sysadmindoc.callshield.service

import android.content.Context
import com.sysadmindoc.callshield.data.CallbackDetector
import com.sysadmindoc.callshield.data.HardBlockStyle
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.model.InboundOnlyNumber
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext

/**
 * Minimal device-encrypted mirror used only before the first unlock after boot.
 * The full database and settings remain credential-encrypted; direct boot can
 * enforce explicit user blocks and essential call preferences only.
 */
internal object DirectBootScreeningStore {
    data class Snapshot(
        val ready: Boolean = false,
        val blockCallsEnabled: Boolean = true,
        val blockUnknownEnabled: Boolean = false,
        val silentVoicemailEnabled: Boolean = false,
        val blockedNumbers: Map<String, Long?> = emptyMap(),
        /** An "Expecting a call" window survives a reboot, so hidden callers ring until it ends. */
        val expectingCallUntil: Long = 0L,
        /** Numbers the user says never call them; a call from one is turned away before unlock too. */
        val inboundOnlyNumbers: Set<String> = emptySet(),
        /** How a rejected call shows up, so a quiet choice stays quiet before the first unlock too. */
        val hardBlockStyle: HardBlockStyle = HardBlockStyle.REJECT,
        /** How long hidden callers ring after an emergency call, in minutes, or 0 while that's off. */
        val emergencyCallbackMinutes: Int = CallbackDetector.DEFAULT_EMERGENCY_CALLBACK_WINDOW_MINUTES,
    ) {
        fun rejectsHiddenCaller(now: Long = System.currentTimeMillis()): Boolean = blockUnknownEnabled && expectingCallUntil <= now

        fun isBlocked(
            normalizedNumber: String,
            now: Long = System.currentTimeMillis(),
        ): Boolean {
            if (normalizedNumber !in blockedNumbers) return false
            return blockedNumbers[normalizedNumber]?.let { it > now } ?: true
        }

        /** Why a call from [normalizedNumber] is turned away, as the log says it, or null when it rings. */
        fun blockReason(
            normalizedNumber: String,
            now: Long = System.currentTimeMillis(),
        ): BlockReasonCode? =
            when {
                normalizedNumber.isBlank() -> BlockReasonCode.HIDDEN_NUMBER.takeIf { rejectsHiddenCaller(now) }
                normalizedNumber in inboundOnlyNumbers -> BlockReasonCode.INBOUND_ONLY
                !isBlocked(normalizedNumber, now) -> null
                blockedNumbers[normalizedNumber] == null -> BlockReasonCode.USER_BLOCKLIST
                else -> BlockReasonCode.TEMPORARY_BLOCK
            }
    }

    private data class MirrorInput(
        val blockedNumbers: List<SpamNumber>,
        val blockCallsEnabled: Boolean,
        val blockUnknownEnabled: Boolean,
        val silentVoicemailEnabled: Boolean,
        val expectingCallUntil: Long,
        val inboundOnlyNumbers: List<InboundOnlyNumber> = emptyList(),
        val hardBlockStyle: HardBlockStyle = HardBlockStyle.REJECT,
        val emergencyCallbackMinutes: Int = 0,
    )

    private const val PREFS_NAME = "direct_boot_screening"
    private const val KEY_READY = "ready"
    private const val KEY_BLOCK_CALLS = "block_calls"
    private const val KEY_BLOCK_UNKNOWN = "block_unknown"
    private const val KEY_SILENT_VOICEMAIL = "silent_voicemail"
    private const val KEY_BLOCKED_NUMBERS = "blocked_numbers"
    private const val KEY_EXPECTING_CALL_UNTIL = "expecting_call_until"
    private const val KEY_INBOUND_ONLY = "inbound_only_numbers"
    private const val KEY_HARD_BLOCK_STYLE = "hard_block_style"
    private const val KEY_EMERGENCY_CALLBACK_MINUTES = "emergency_callback_minutes"
    private const val ENTRY_SEPARATOR = '|'

    suspend fun observeAndMirror(
        context: Context,
        repository: SpamRepository,
    ) {
        combine(
            repository.getUserBlockedNumbers(),
            repository.blockCallsEnabled,
            repository.blockUnknownEnabled,
            repository.silentVoicemailEnabled,
            repository.expectingCallUntil,
        ) { blockedNumbers, blockCalls, blockUnknown, silentVoicemail, expectingCallUntil ->
            MirrorInput(blockedNumbers, blockCalls, blockUnknown, silentVoicemail, expectingCallUntil)
        }.combine(repository.observeInboundOnlyNumbers()) { input, inboundOnly ->
            input.copy(inboundOnlyNumbers = inboundOnly)
        }.combine(repository.hardBlockStyle) { input, style ->
            input.copy(hardBlockStyle = style)
        }.combine(
            repository.emergencyCallbackGraceEnabled.combine(repository.emergencyCallbackWindowMinutes) { on, minutes -> if (on) minutes else 0 },
        ) { input, minutes ->
            input.copy(emergencyCallbackMinutes = minutes)
        }.collectLatest { input ->
            write(
                context = context,
                blockedNumbers = input.blockedNumbers,
                blockCallsEnabled = input.blockCallsEnabled,
                blockUnknownEnabled = input.blockUnknownEnabled,
                silentVoicemailEnabled = input.silentVoicemailEnabled,
                expectingCallUntil = input.expectingCallUntil,
                inboundOnlyNumbers = input.inboundOnlyNumbers,
                hardBlockStyle = input.hardBlockStyle,
                emergencyCallbackMinutes = input.emergencyCallbackMinutes,
            )
            // Only a phone that can turn a call away before the unlock has one to log after it.
            if (input.blockCallsEnabled && (input.blockUnknownEnabled || input.blockedNumbers.isNotEmpty() || input.inboundOnlyNumbers.isNotEmpty())) {
                LockedCallLog.prepareKeys(context)
            }
        }
    }

    suspend fun write(
        context: Context,
        blockedNumbers: List<SpamNumber>,
        blockCallsEnabled: Boolean,
        blockUnknownEnabled: Boolean,
        silentVoicemailEnabled: Boolean,
        expectingCallUntil: Long = 0L,
        inboundOnlyNumbers: List<InboundOnlyNumber> = emptyList(),
        hardBlockStyle: HardBlockStyle = HardBlockStyle.REJECT,
        emergencyCallbackMinutes: Int = CallbackDetector.DEFAULT_EMERGENCY_CALLBACK_WINDOW_MINUTES,
    ) = withContext(Dispatchers.IO) {
        val entries =
            blockedNumbers
                .asSequence()
                .filter(SpamNumber::isUserBlocked)
                .filter { number -> number.number.isNotBlank() && ENTRY_SEPARATOR !in number.number }
                .map { number -> "${number.expiresAt ?: 0L}$ENTRY_SEPARATOR${number.number}" }
                .toSet()
        check(
            preferences(context)
                .edit()
                .putBoolean(KEY_READY, true)
                .putBoolean(KEY_BLOCK_CALLS, blockCallsEnabled)
                .putBoolean(KEY_BLOCK_UNKNOWN, blockUnknownEnabled)
                .putBoolean(KEY_SILENT_VOICEMAIL, silentVoicemailEnabled)
                .putStringSet(KEY_BLOCKED_NUMBERS, entries)
                .putLong(KEY_EXPECTING_CALL_UNTIL, expectingCallUntil)
                .putStringSet(KEY_INBOUND_ONLY, inboundOnlyNumbers.map { it.number }.filter(String::isNotBlank).toSet())
                .putString(KEY_HARD_BLOCK_STYLE, hardBlockStyle.storageKey)
                .putInt(KEY_EMERGENCY_CALLBACK_MINUTES, emergencyCallbackMinutes)
                .commit(),
        ) { "Failed to persist the direct-boot screening mirror" }
    }

    fun read(context: Context): Snapshot {
        val prefs = preferences(context)
        val blocked =
            prefs
                .getStringSet(KEY_BLOCKED_NUMBERS, emptySet())
                .orEmpty()
                .mapNotNull(::decodeEntry)
                .toMap()
        return Snapshot(
            ready = prefs.getBoolean(KEY_READY, false),
            blockCallsEnabled = prefs.getBoolean(KEY_BLOCK_CALLS, true),
            blockUnknownEnabled = prefs.getBoolean(KEY_BLOCK_UNKNOWN, false),
            silentVoicemailEnabled = prefs.getBoolean(KEY_SILENT_VOICEMAIL, false),
            blockedNumbers = blocked,
            expectingCallUntil = prefs.getLong(KEY_EXPECTING_CALL_UNTIL, 0L),
            inboundOnlyNumbers = prefs.getStringSet(KEY_INBOUND_ONLY, emptySet()).orEmpty().toSet(),
            hardBlockStyle = HardBlockStyle.fromStorageKey(prefs.getString(KEY_HARD_BLOCK_STYLE, null)),
            emergencyCallbackMinutes =
                prefs.getInt(KEY_EMERGENCY_CALLBACK_MINUTES, CallbackDetector.DEFAULT_EMERGENCY_CALLBACK_WINDOW_MINUTES),
        )
    }

    internal fun clearForTest(context: Context) {
        preferences(context).edit().clear().commit()
    }

    private fun decodeEntry(entry: String): Pair<String, Long?>? {
        val separator = entry.indexOf(ENTRY_SEPARATOR)
        if (separator <= 0 || separator == entry.lastIndex) return null
        val expiry = entry.substring(0, separator).toLongOrNull() ?: return null
        val number = entry.substring(separator + 1).takeIf(String::isNotBlank) ?: return null
        return number to expiry.takeIf { it > 0L }
    }

    private fun preferences(context: Context) =
        context
            .createDeviceProtectedStorageContext()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
