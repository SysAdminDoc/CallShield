package com.sysadmindoc.callshield.data

import android.content.Context
import android.net.Uri
import android.util.Log
import com.squareup.moshi.JsonClass
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.local.AppDatabase
import com.sysadmindoc.callshield.data.local.SpamDao
import com.sysadmindoc.callshield.data.model.BlockedCall
import com.sysadmindoc.callshield.data.model.CallerLabel
import com.sysadmindoc.callshield.data.model.ExternalBlocklistSubscription
import com.sysadmindoc.callshield.data.model.HashWildcardRule
import com.sysadmindoc.callshield.data.model.InboundOnlyNumber
import com.sysadmindoc.callshield.data.model.ListNumberPlan
import com.sysadmindoc.callshield.data.model.RestoreJournal
import com.sysadmindoc.callshield.data.model.SmsKeywordRule
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import com.sysadmindoc.callshield.data.model.WildcardRule
import com.sysadmindoc.callshield.data.repository.DB_PREFIX_MIN_MATCHES_DEFAULT
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import com.sysadmindoc.callshield.service.AnswerHangUpController
import com.sysadmindoc.callshield.util.filterAsciiDigits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Full app backup/restore — settings, blocklist, whitelist, wildcard rules, call log.
 *
 * ## Versioning
 *
 * - **v1**: initial schema (numbers, whitelist).
 * - **v2**: added wildcard rules and keyword rules. Whitelist gained
 *   `isEmergency`.
 * - **v3** (v1.6.3): wildcard and keyword rules now carry their
 *   schedule columns (`scheduleDays`, `scheduleStartHour`,
 *   `scheduleEndHour`). Prior backups silently dropped the schedule,
 *   so a time-gated rule round-tripped through a v2 backup would fire
 *   24/7 after restore.
 * - **v4**: added selective sections, range rules, non-secret settings,
 *   and blocked-call/SMS logs.
 * - **v5**: preserves temporary block/allow expiry and the selected
 *   notification-screening apps.
 * - **v6**: preserves per-category call actions.
 * - **v7**: preserves the privacy-safe keys for selected contact-group scope.
 * - **v8**: includes stable block reason codes and deciding rule IDs in logs.
 * - **v9**: includes privacy-safe checker cutoff/error diagnostics in logs.
 *   Since 1.11.0 a whitelist entry may also carry `rangeDigits`, the number
 *   block it covers; an older reader ignores the field and keeps the exact
 *   number, so the version stays 9. The settings block may also carry
 *   `externalBlocklists`, the subscribed lists without this phone's fetch
 *   state; an older reader ignores it, and a backup without it leaves the
 *   phone's lists alone. The blocked-numbers section may also carry
 *   `inboundOnlyNumbers`, the numbers the user says never call them; an
 *   older reader ignores those too. The settings block may also carry
 *   `callTimeLimit`, the call time limit and its trusted person; an older
 *   reader ignores it, and a backup without it leaves the phone's alone.
 *   A whitelist entry may also carry `name`, the private name the user gave
 *   the caller; an older reader ignores it, and an entry without it keeps
 *   the name a local entry for the number already has. It may also carry
 *   `reminder`, the question to ask that caller, which travels the same way
 *   as the name. A trusted entry's photo and ring sound never go in a backup;
 *   a restore that replaces the trusted list keeps them for the numbers it
 *   brings back.
 *   A subscribed list may also carry `kind` ("labels" for a caller label
 *   list) and `format`; one with neither is a blocklist, as before. A label
 *   list's link goes in `labelListUrl`, not `url`, and one imported from a
 *   file carries its `id` and its `labels` instead. An older reader skips a
 *   list without a `url`, so it never takes a label list for a blocklist.
 *   A list's `minReports` is the fewest reports its rows need; an older reader
 *   ignores it and uses every row.
 *   A log entry may also carry `simLabel`, the SIM a call came in on; an
 *   older reader ignores it. A keyword rule may also carry `ignoreAccents`;
 *   an older reader ignores it and matches accents as written, and a backup
 *   without it restores the rule with it off.
 *   Wildcard and range rules that end on their own go in
 *   `endingWildcardRules` and `endingRangeRules`, not with the rest. An older
 *   reader would take one from the usual list as a rule that blocks for good;
 *   it ignores these.
 *   The reader accepts v1-v9; the writer emits v9.
 *   Older backups that don't carry schedule fields are restored with
 *   all-zeros — the Kotlin defaults on [WildcardRule] and
 *   [SmsKeywordRule] treat that as "always active", preserving
 *   pre-v3 behavior.
 */
@Suppress("TooManyFunctions")
object BackupRestore {
    private const val MIN_IMPORTED_DIGITS = 5

    /** Length cap for a non-numeric log sender identity kept verbatim on restore. */
    private const val MAX_LOG_IDENTITY_LEN = 64
    private const val MAX_SIM_LABEL_LEN = 80
    private const val CURRENT_BACKUP_VERSION = 9
    private const val OLDEST_SUPPORTED_VERSION = 1

    /** The start of 2100, the latest end date a restored rule may have. */
    private const val LAST_RULE_END = 4_102_444_800_000L
    internal const val MAX_BACKUP_RESTORE_ROWS = MAX_IMPORT_ROWS

    private val moshi = JsonMoshi.shared
    private val backupSettingsAdapter = moshi.adapter(BackupSettings::class.java)
    private val whitespaceRun = Regex("[\\s\\p{Cntrl}]+")

    enum class BackupSection {
        BLOCKED_NUMBERS,
        WHITELIST,
        WILDCARD_RULES,
        RANGE_RULES,
        KEYWORD_RULES,
        SETTINGS,
        LOGS,
    }

    val defaultExportSections: Set<BackupSection> =
        setOf(
            BackupSection.BLOCKED_NUMBERS,
            BackupSection.WHITELIST,
            BackupSection.WILDCARD_RULES,
            BackupSection.RANGE_RULES,
            BackupSection.KEYWORD_RULES,
            BackupSection.SETTINGS,
        )

    val defaultRestoreSections: Set<BackupSection> = defaultExportSections

    @JsonClass(generateAdapter = true)
    data class Backup(
        val version: Int = CURRENT_BACKUP_VERSION,
        val app: String = "CallShield",
        val timestamp: Long = System.currentTimeMillis(),
        val blockedNumbers: List<BackupNumber> = emptyList(),
        val whitelistNumbers: List<BackupWhitelist> = emptyList(),
        val wildcardRules: List<BackupWildcard> = emptyList(),
        val keywordRules: List<BackupKeyword> = emptyList(),
        val rangeRules: List<BackupRangeRule> = emptyList(),
        val settings: BackupSettings? = null,
        val logs: List<BackupLogEntry> = emptyList(),
        /** Restored with [BackupSection.BLOCKED_NUMBERS]. */
        val inboundOnlyNumbers: List<BackupInboundOnly> = emptyList(),
        /** Only in a file: the rules with an end date, which [backupFromJson] puts back in [wildcardRules]. */
        val endingWildcardRules: List<BackupWildcard> = emptyList(),
        /** Only in a file, as [endingWildcardRules] is. */
        val endingRangeRules: List<BackupRangeRule> = emptyList(),
    )

    @JsonClass(generateAdapter = true)
    data class BackupInboundOnly(
        val number: String,
        val description: String = "",
        val addedAt: Long? = null,
    )

    @JsonClass(generateAdapter = true)
    data class BackupNumber(
        val number: String,
        val type: String,
        val description: String,
        val expiresAt: Long? = null,
        /** When it was blocked, for the newest-first sort; null in older backups, which restore it as the restore time. */
        val blockedAt: Long? = null,
    )

    @JsonClass(generateAdapter = true)
    data class BackupWhitelist(
        val number: String,
        val description: String,
        val isEmergency: Boolean = false,
        val expiresAt: Long? = null,
        val rangeDigits: Int = 0,
        val name: String = "",
        val reminder: String = "",
    )

    @JsonClass(generateAdapter = true)
    data class BackupWildcard(
        val pattern: String,
        val isRegex: Boolean,
        val description: String,
        val enabled: Boolean,
        /**
         * Bitmask of active weekdays; see [TimeSchedule]. Defaults to
         * `0` for backward compatibility with pre-v3 backups, which is
         * interpreted as "always active".
         */
        val scheduleDays: Int = 0,
        val scheduleStartHour: Int = 0,
        val scheduleEndHour: Int = 0,
        /** When the rule ends; null in older backups and for a rule that stays. */
        val expiresAt: Long? = null,
    )

    @JsonClass(generateAdapter = true)
    data class BackupKeyword(
        val keyword: String,
        val caseSensitive: Boolean,
        val description: String,
        val enabled: Boolean,
        val scheduleDays: Int = 0,
        val scheduleStartHour: Int = 0,
        val scheduleEndHour: Int = 0,
        val ignoreAccents: Boolean = false,
    )

    @JsonClass(generateAdapter = true)
    data class BackupRangeRule(
        val pattern: String,
        val description: String,
        val enabled: Boolean,
        val scheduleDays: Int = 0,
        val scheduleStartHour: Int = 0,
        val scheduleEndHour: Int = 0,
        /** When the rule ends; null in older backups and for a rule that stays. */
        val expiresAt: Long? = null,
    )

    @Suppress("LongParameterList")
    @JsonClass(generateAdapter = true)
    data class BackupSettings(
        val blockCallsEnabled: Boolean = true,
        val blockSmsEnabled: Boolean = true,
        val blockUnknownEnabled: Boolean = false,
        val stirShakenEnabled: Boolean = true,
        /** Null when it was never touched, so the phone it's restored on starts with its own country's default. */
        val stirTrustedAllowEnabled: Boolean? = null,
        /** Older versions wrote [stirTrustedAllowEnabled] as true when nobody had touched it, so only a marked true is a choice. */
        val stirTrustedAllowChosen: Boolean = false,
        val contactVerifyWarningEnabled: Boolean = true,
        val autoMuteLowConfidenceEnabled: Boolean = false,
        val neighborSpoofEnabled: Boolean = true,
        val heuristicsEnabled: Boolean = true,
        val smsContentEnabled: Boolean = true,
        val smsBurstEnabled: Boolean = true,
        val urlhausStripQueryEnabled: Boolean = true,
        val urlhausRemoteLookupEnabled: Boolean = false,
        val liveCallerEnrichmentEnabled: Boolean = false,
        // A backup from before #77 restores the PhoneBlock check off: it sends numbers out, so it stays a choice made on this phone.
        val phoneBlockLookupEnabled: Boolean = false,
        val contactWhitelistEnabled: Boolean = true,
        val contactsOnlyEnabled: Boolean = false,
        val dbPrefixExpansionEnabled: Boolean = false,
        val dbPrefixMinMatches: Int = DB_PREFIX_MIN_MATCHES_DEFAULT,
        val aggressiveModeEnabled: Boolean = false,
        val answeredCallerTrustEnabled: Boolean = true,
        val answeredCallerThreshold: Int = CallbackDetector.DEFAULT_ANSWERED_CALLER_THRESHOLD,
        val answeredCallerWindowDays: Int = CallbackDetector.DEFAULT_ANSWERED_CALLER_WINDOW_DAYS,
        val emergencyCallbackGraceEnabled: Boolean = true,
        val emergencyCallbackWindowMinutes: Int = CallbackDetector.DEFAULT_EMERGENCY_CALLBACK_WINDOW_MINUTES,
        val timeBlockEnabled: Boolean = false,
        val timeBlockStartHour: Int = 22,
        val timeBlockEndHour: Int = 7,
        val frequencyEscalationEnabled: Boolean = true,
        val frequencyThreshold: Int = 3,
        val autoCleanupEnabled: Boolean = false,
        val cleanupDays: Int = 30,
        val mlScorerEnabled: Boolean = true,
        val rcsFilterEnabled: Boolean = true,
        val postCallScreenEnabled: Boolean = false,
        val silentVoicemailEnabled: Boolean = false,
        val answerHangUpEnabled: Boolean = false,
        val hangUpDelaySeconds: Int = AnswerHangUpController.DEFAULT_DELAY_SECONDS,
        val hardBlockStyle: String = HardBlockStyle.REJECT.storageKey,
        val pushAlertEnabled: Boolean = true,
        val pushAlertDisabledPackages: List<String> = emptyList(),
        val regionBlockEnabled: Boolean = false,
        val allowedRegions: List<String> = emptyList(),
        val cnapBlockPatterns: List<String> = emptyList(),
        val categoryCallActions: List<String> = emptyList(),
        val selectedContactGroups: List<String> = emptyList(),
        val outgoingRiskWarningEnabled: Boolean = false,
        val activeProfileName: String? = null,
        val notificationScreeningPackages: List<String>? = null,
        /** Preference key names of the [RegulatoryPrefix] rules that are on. */
        val enabledRegulatoryPrefixes: List<String> = emptyList(),
        /** Key names of the on-by-default rules turned off; one in neither list follows the phone's region. */
        val disabledRegulatoryPrefixes: List<String> = emptyList(),
        val meetingModeEnabled: Boolean = false,
        val meetingModeApps: List<String> = emptyList(),
        // Null in a backup made before these were saved, which leaves the
        // current value alone rather than resetting it.
        val outgoingCallHoldEnabled: Boolean? = null,
        val blockInternationalEnabled: Boolean? = null,
        val meetingModeCalendarEnabled: Boolean? = null,
        /** Empty when no country is allowed, null in a backup from before this was saved. */
        val internationalAllowed: List<String>? = null,
        val appTheme: String? = null,
        val appUpdateChecksEnabled: Boolean? = null,
        val strictOfflineEnabled: Boolean? = null,
        /** "" when the backed-up phone had no mirror. */
        val feedMirrorUrl: String? = null,
        /** The subscribed lists, or null in a backup from before they were saved. */
        val externalBlocklists: List<BackupExternalBlocklist>? = null,
        val callTimeLimit: BackupCallTimeLimit? = null,
        /** Senior care's switches, or null in a backup from before they existed. */
        val seniorCare: BackupSeniorCare? = null,
        /** Messenger call buttons switched off, or null in a backup from before they existed. */
        val messengerCallsOff: List<String>? = null,
        /** Each number's messenger as "number=package", oldest first, or null in an older backup. */
        val messengerCallDefaults: List<String>? = null,
        /** "Tell me when a call is on 2G", or null in a backup from before it existed. */
        val twoGCallNoticeEnabled: Boolean? = null,
        /** "Emergency alert status", or null in a backup from before it existed. */
        val emergencyAlertStatusEnabled: Boolean? = null,
        /** "Hide codes during calls", or null in a backup from before it existed. */
        val hideCodesDuringCallsEnabled: Boolean? = null,
        val remoteControlAppWarningEnabled: Boolean? = null,
        /** The emergency contacts on the lock screen, or null in a backup from before they existed. */
        val lockScreenCall: BackupLockScreenCall? = null,
    )

    /** Emergency contacts on the lock screen (#80), each person as "number=name". */
    @JsonClass(generateAdapter = true)
    data class BackupLockScreenCall(
        val enabled: Boolean = false,
        val people: List<String> = emptyList(),
    )

    /** The call time limit and its trusted person; a blank number means nobody is set. */
    @JsonClass(generateAdapter = true)
    data class BackupCallTimeLimit(
        val enabled: Boolean = false,
        val minutes: Int = CallTimeLimitPolicy.DEFAULT_MINUTES,
        val scope: String = CallTimeLimitPolicy.Scope.NOT_IN_CONTACTS.storageKey,
        val trustedPersonName: String = "",
        val trustedPersonNumber: String = "",
        val strictUnknown: Boolean = false,
        /** Hang up a placed call nobody answers; null in a backup from before it existed, which leaves it as it is. */
        val ringTimeout: Boolean? = null,
        val ringTimeoutSeconds: Int? = null,
    )

    /** Senior care as the user set it up; see [SeniorCareSettings]. The user's own attention sounds stay out, like every sound file. */
    @Suppress("LongParameterList")
    @JsonClass(generateAdapter = true)
    data class BackupSeniorCare(
        val enabled: Boolean = false,
        val ringerFloor: Boolean = false,
        val ringerFloorPercent: Int = SeniorCareSettings.DEFAULT_FLOOR_PERCENT,
        val escalatingRing: Boolean = false,
        val escalateAfterSeconds: Int = SeniorCareSettings.DEFAULT_ESCALATE_AFTER_SECONDS,
        val missedCallReminders: Boolean = false,
        val reminderMinutes: Int = SeniorCareSettings.DEFAULT_REMINDER_MINUTES,
        val spokenReminder: Boolean = false,
        val flashAlerts: Boolean = false,
        val speakCaller: Boolean = false,
        val strongVibration: Boolean = false,
        val hideBlockButtons: Boolean = false,
        val speakerOnAnswer: Boolean = false,
        val callVolumeFloor: Boolean = false,
        val callVolumePercent: Int = SeniorCareSettings.DEFAULT_CALL_VOLUME_PERCENT,
        val pulseScreen: Boolean = false,
        val attentionSound: Boolean = false,
        val attentionSounds: List<String> = listOf(AttentionSound.TWIN_BELL.id),
        val attentionRotation: String = AttentionRotation.SAME.id,
        val attentionSince: Int = 0,
        val varyReminders: Boolean = false,
        val reminderCard: Boolean = false,
        val recentsEndReminders: Boolean = false,
        val vibrationPattern: String? = null,
        val soundGainDb: Int = SoundTuning.DEFAULT_GAIN_DB,
        val soundShape: String? = null,
        val speechEngine: String = "",
        val softerAtNight: Boolean = false,
        val nightStartMinutes: Int = SeniorCareSettings.DEFAULT_NIGHT_START_MINUTES,
        val nightEndMinutes: Int = SeniorCareSettings.DEFAULT_NIGHT_END_MINUTES,
        val nightCapPercent: Int = SeniorCareSettings.DEFAULT_NIGHT_CAP_PERCENT,
        val nightTrustedExempt: Boolean = true,
    ) {
        fun toSettings(): SeniorCareSettings =
            SeniorCareSettings(
                enabled = enabled,
                ringerFloor = ringerFloor,
                ringerFloorPercent = ringerFloorPercent,
                escalatingRing = escalatingRing,
                escalateAfterSeconds = escalateAfterSeconds,
                missedCallReminders = missedCallReminders,
                reminderMinutes = reminderMinutes,
                spokenReminder = spokenReminder,
                flashAlerts = flashAlerts,
                speakCaller = speakCaller,
                strongVibration = strongVibration,
                hideBlockButtons = hideBlockButtons,
                speakerOnAnswer = speakerOnAnswer,
                callVolumeFloor = callVolumeFloor,
                callVolumePercent = callVolumePercent,
                pulseScreen = pulseScreen,
                attentionSound = attentionSound,
                attentionSounds = attentionSounds.toSet(),
                attentionRotation = AttentionRotation.of(attentionRotation),
                attentionSince = attentionSince,
                varyReminders = varyReminders,
                reminderCard = reminderCard,
                recentsEndReminders = recentsEndReminders,
                vibrationPattern = VibrationPattern.of(vibrationPattern),
                soundGainDb = soundGainDb,
                soundShape = SoundShape.of(soundShape),
                speechEngine = speechEngine,
                softerAtNight = softerAtNight,
                nightStartMinutes = nightStartMinutes,
                nightEndMinutes = nightEndMinutes,
                nightCapPercent = nightCapPercent,
                nightTrustedExempt = nightTrustedExempt,
            ).sanitized()

        companion object {
            fun of(settings: SeniorCareSettings): BackupSeniorCare =
                with(settings.sanitized()) {
                    BackupSeniorCare(
                        enabled = enabled,
                        ringerFloor = ringerFloor,
                        ringerFloorPercent = ringerFloorPercent,
                        escalatingRing = escalatingRing,
                        escalateAfterSeconds = escalateAfterSeconds,
                        missedCallReminders = missedCallReminders,
                        reminderMinutes = reminderMinutes,
                        spokenReminder = spokenReminder,
                        flashAlerts = flashAlerts,
                        speakCaller = speakCaller,
                        strongVibration = strongVibration,
                        hideBlockButtons = hideBlockButtons,
                        speakerOnAnswer = speakerOnAnswer,
                        callVolumeFloor = callVolumeFloor,
                        callVolumePercent = callVolumePercent,
                        pulseScreen = pulseScreen,
                        attentionSound = attentionSound,
                        attentionSounds = attentionSounds.sorted(),
                        attentionRotation = attentionRotation.id,
                        attentionSince = attentionSince,
                        varyReminders = varyReminders,
                        reminderCard = reminderCard,
                        recentsEndReminders = recentsEndReminders,
                        vibrationPattern = vibrationPattern.id,
                        soundGainDb = soundGainDb,
                        soundShape = soundShape.id,
                        speechEngine = speechEngine,
                        softerAtNight = softerAtNight,
                        nightStartMinutes = nightStartMinutes,
                        nightEndMinutes = nightEndMinutes,
                        nightCapPercent = nightCapPercent,
                        nightTrustedExempt = nightTrustedExempt,
                    )
                }
        }
    }

    /**
     * A subscribed list as the user set it up. The last fetch, its counts and
     * errors belong to the phone that fetched it, so a restored list starts as
     * a new one and downloads on the next refresh.
     */
    @JsonClass(generateAdapter = true)
    data class BackupExternalBlocklist(
        val url: String,
        val label: String,
        val enabled: Boolean = true,
        /** How a catalog list writes its country's numbers, so a restored one reads them the same way. */
        val numberPlan: ListNumberPlan? = null,
        val catalogId: String = "",
        /** "labels" for a caller label list; a backup from before them has none and means a blocklist. */
        val kind: String = ExternalBlocklistSubscription.KIND_BLOCKLIST,
        val format: String = "",
        /** A label list imported from a file has no link, so it's known by its id... */
        val id: String = "",
        /** ...and carries its labels, since there's nothing to download them from again. */
        val labels: List<BackupCallerLabel>? = null,
        /**
         * A label list's link, in a backup file. It stays out of [url] there,
         * since an app from before label lists would read it as a blocklist
         * and block every number it names; that app skips a list without a link.
         */
        val labelListUrl: String = "",
        /** The fewest reports a row of the list needs to be used. */
        val minReports: Int = 1,
    ) {
        /** What tells two lists apart: the link, or a file list's id. */
        val key: String get() = url.ifBlank { labelListUrl }.ifBlank { "file:$id" }
    }

    /** One label from a label list imported from a file. */
    @JsonClass(generateAdapter = true)
    data class BackupCallerLabel(
        val number: String,
        val label: String = "",
        val category: String = "",
    )

    @Suppress("LongParameterList")
    @JsonClass(generateAdapter = true)
    data class BackupLogEntry(
        val number: String,
        val timestamp: Long,
        val type: String = "unknown",
        val wasBlocked: Boolean = true,
        val isCall: Boolean = true,
        val smsBody: String? = null,
        val matchReason: String = "",
        /** Stable wire value; matchReason remains only for backward-compatible round trips. */
        val reasonCode: String = "",
        val confidence: Int = 100,
        val logKey: String? = null,
        val ruleId: Long? = null,
        val pipelineDiagnostic: String? = null,
        val origid: String? = null,
        val simLabel: String? = null,
    )

    enum class RestoreMode { MERGE, REPLACE }

    data class RestoreCounts(
        val blockedNumbers: Int = 0,
        val whitelistNumbers: Int = 0,
        val wildcardRules: Int = 0,
        val keywordRules: Int = 0,
        val rangeRules: Int = 0,
        val settings: Int = 0,
        val logs: Int = 0,
    ) {
        val total: Int
            get() = blockedNumbers + whitelistNumbers + wildcardRules + keywordRules + rangeRules + settings + logs
    }

    data class RestorePayload(
        val blockedNumbers: List<BackupNumber> = emptyList(),
        val whitelistNumbers: List<BackupWhitelist> = emptyList(),
        val wildcardRules: List<BackupWildcard> = emptyList(),
        val keywordRules: List<BackupKeyword> = emptyList(),
        val rangeRules: List<BackupRangeRule> = emptyList(),
        val settings: BackupSettings? = null,
        val logs: List<BackupLogEntry> = emptyList(),
        val inboundOnlyNumbers: List<BackupInboundOnly> = emptyList(),
    ) {
        val counts: RestoreCounts
            get() =
                RestoreCounts(
                    // A never-calls mark is a block for calls, so it counts with them.
                    blockedNumbers = blockedNumbers.size + inboundOnlyNumbers.size,
                    whitelistNumbers = whitelistNumbers.size,
                    wildcardRules = wildcardRules.size,
                    keywordRules = keywordRules.size,
                    rangeRules = rangeRules.size,
                    settings = if (settings != null) 1 else 0,
                    logs = logs.size,
                )
    }

    data class RestorePreview(
        val counts: RestoreCounts,
        val conflicts: RestoreCounts,
        val backupTimestamp: Long,
        val payload: RestorePayload,
        val selectedSections: Set<BackupSection> = defaultRestoreSections,
    )

    data class RestorePreviewResult(
        val success: Boolean,
        val message: String,
        val preview: RestorePreview? = null,
    )

    data class RestoreResult(
        val success: Boolean,
        val message: String,
        /** Set after a Replace: what it overwrote, so it can be put back. */
        val undo: RestoreUndo? = null,
    )

    /** The sections a Replace was about to clear, as they stood just before it ran. */
    class RestoreUndo internal constructor(
        internal val payload: RestorePayload,
        internal val sections: Set<BackupSection>,
    )

    internal enum class RestoreFailure {
        INVALID_FORMAT,
        WRONG_APP,
        UNSUPPORTED_VERSION,
        EMPTY,
        TOO_MANY_ITEMS,
        NO_VALID_ITEMS,
    }

    internal sealed interface RestoreValidation {
        data class Valid(
            val payload: RestorePayload,
            val timestamp: Long,
        ) : RestoreValidation

        data class Invalid(
            val failure: RestoreFailure,
            val version: Int? = null,
        ) : RestoreValidation
    }

    suspend fun createBackup(
        context: Context,
        sections: Set<BackupSection> = defaultExportSections,
    ): String =
        withContext(Dispatchers.IO) {
            val backup =
                buildBackup(
                    dao = AppDatabase.getInstance(context).spamDao(),
                    repo = SpamRepository.getInstance(context),
                    sections = sections,
                )
            val adapter = moshi.adapter(Backup::class.java).indent("  ")
            adapter.toJson(backup.asWritten())
        }

    /**
     * The selected sections as a [Backup]. [rowCap] bounds the export to what
     * restore accepts; the log absorbs the trim.
     */
    @Suppress("LongMethod")
    internal suspend fun buildBackup(
        dao: SpamDao,
        repo: SpamRepository,
        sections: Set<BackupSection>,
        rowCap: Int = MAX_BACKUP_RESTORE_ROWS,
    ): Backup {
        val numbers =
            if (BackupSection.BLOCKED_NUMBERS in sections) {
                dao.getUserBlockedNumbers().first().map {
                    // Export pulls only user-sourced rows, and restore always
                    // recreates them as source="user" (so sync's replaceBySource
                    // can't wipe them), so provenance isn't part of the schema.
                    BackupNumber(it.number, it.type, it.description, it.expiresAt, it.blockedAt)
                }
            } else {
                emptyList()
            }
        val inboundOnly =
            if (BackupSection.BLOCKED_NUMBERS in sections) {
                dao.getInboundOnlyNumbers().map { BackupInboundOnly(it.number, it.description, it.addedAt) }
            } else {
                emptyList()
            }
        val whitelist =
            if (BackupSection.WHITELIST in sections) {
                // The user's own backup holds names and notes plain: another phone
                // has another key. A restore seals them again.
                dao.getAllWhitelist().first().map { stored ->
                    val entry = stored.openedPrivateFields()
                    BackupWhitelist(entry.number, entry.description, entry.isEmergency, entry.expiresAt, entry.rangeDigits, entry.name, entry.reminder)
                }
            } else {
                emptyList()
            }
        val wildcards =
            if (BackupSection.WILDCARD_RULES in sections) {
                dao.getAllWildcardRules().first().map {
                    BackupWildcard(
                        pattern = it.pattern,
                        isRegex = it.isRegex,
                        description = it.description,
                        enabled = it.enabled,
                        scheduleDays = it.scheduleDays,
                        scheduleStartHour = it.scheduleStartHour,
                        scheduleEndHour = it.scheduleEndHour,
                        expiresAt = it.expiresAt,
                    )
                }
            } else {
                emptyList()
            }
        val keywords =
            if (BackupSection.KEYWORD_RULES in sections) {
                dao.getAllKeywordRules().first().map {
                    BackupKeyword(
                        keyword = it.keyword,
                        caseSensitive = it.caseSensitive,
                        description = it.description,
                        enabled = it.enabled,
                        scheduleDays = it.scheduleDays,
                        scheduleStartHour = it.scheduleStartHour,
                        scheduleEndHour = it.scheduleEndHour,
                        ignoreAccents = it.ignoreAccents,
                    )
                }
            } else {
                emptyList()
            }
        val ranges =
            if (BackupSection.RANGE_RULES in sections) {
                dao.getAllHashWildcardRules().first().map {
                    BackupRangeRule(
                        pattern = it.pattern,
                        description = it.description,
                        enabled = it.enabled,
                        scheduleDays = it.scheduleDays,
                        scheduleStartHour = it.scheduleStartHour,
                        scheduleEndHour = it.scheduleEndHour,
                        expiresAt = it.expiresAt,
                    )
                }
            } else {
                emptyList()
            }
        val settings =
            if (BackupSection.SETTINGS in sections) {
                repo.readPrefsSnapshot().toBackupSettings().withFileLabelLists(dao)
            } else {
                null
            }
        val nonLogRows =
            numbers.size + inboundOnly.size + whitelist.size + wildcards.size + keywords.size + ranges.size +
                if (settings != null) 1 else 0
        val logBudget = (rowCap - nonLogRows).coerceAtLeast(0)
        // Keep the export within the same row cap that restore enforces, so a
        // large device never produces a backup the app then refuses to import.
        // Read only the newest bounded batches; the log is re-generable and
        // absorbs the trim while user-authored sections remain in full.
        val logs =
            if (BackupSection.LOGS in sections) {
                BackupLogReader.read(dao, logBudget)
            } else {
                emptyList()
            }

        return Backup(
            blockedNumbers = numbers,
            whitelistNumbers = whitelist,
            wildcardRules = wildcards,
            keywordRules = keywords,
            rangeRules = ranges,
            settings = settings,
            logs = logs,
            inboundOnlyNumbers = inboundOnly,
        )
    }

    suspend fun shareBackup(
        context: Context,
        sections: Set<BackupSection> = defaultExportSections,
        passphrase: CharArray? = null,
    ) {
        shareBackupJson(context, createBackup(context, sections), passphrase)
    }

    /** Writes [json] (encrypted when [passphrase] is set) to the share cache and opens the share sheet. */
    internal suspend fun shareBackupJson(
        context: Context,
        json: String,
        passphrase: CharArray?,
    ) {
        val chooserIntent =
            withContext(Dispatchers.IO) {
                val dir = File(context.cacheDir, "backups")
                dir.mkdirs()
                // Timestamped name + prefix-scoped pruning (same pattern as
                // LogExporter): a fixed name would overwrite a prior backup a
                // share target may still be reading through the FileProvider
                // URI, and would collide when two backups run back to back.
                dir
                    .listFiles { file -> file.name.startsWith("callshield_backup_") }
                    ?.forEach { it.delete() }
                val encrypted = passphrase != null && passphrase.isNotEmpty()
                val timestamp = System.currentTimeMillis()
                val file = File(dir, if (encrypted) "callshield_backup_$timestamp.csbackup" else "callshield_backup_$timestamp.json")
                if (encrypted) {
                    file.writeBytes(
                        PortableBackupCrypto.encrypt(
                            json.toByteArray(Charsets.UTF_8),
                            requireNotNull(passphrase),
                        ),
                    )
                } else {
                    file.writeText(json)
                }

                val intent =
                    FileShareIntent.forFile(
                        context = context,
                        file = file,
                        mimeType = if (encrypted) "application/octet-stream" else "application/json",
                        subject = context.getString(R.string.backup_subject),
                    )
                FileShareIntent.chooser(intent, context.getString(R.string.backup_chooser_title))
            }

        withContext(Dispatchers.Main) {
            context.startActivity(chooserIntent)
        }
    }

    /** Writes a backup to [target], the file the person named in the system's file picker. */
    suspend fun saveBackup(
        context: Context,
        target: Uri,
        sections: Set<BackupSection>,
        passphrase: CharArray? = null,
    ) {
        saveBackupJson(context, target, createBackup(context, sections), passphrase)
    }

    /** Writes [json] (encrypted when [passphrase] is set) to [target]. */
    internal suspend fun saveBackupJson(
        context: Context,
        target: Uri,
        json: String,
        passphrase: CharArray?,
    ) {
        withContext(Dispatchers.IO) {
            val plain = json.toByteArray(Charsets.UTF_8)
            val bytes = if (passphrase != null && passphrase.isNotEmpty()) PortableBackupCrypto.encrypt(plain, passphrase) else plain
            // "wt" also cuts a longer file off when the person picked one to replace.
            val output = context.contentResolver.openOutputStream(target, "wt") ?: throw IOException("No stream for the backup file")
            output.use { it.write(bytes) }
        }
    }

    suspend fun restoreFromUri(
        context: Context,
        uri: Uri,
        sections: Set<BackupSection> = defaultRestoreSections,
        passphrase: CharArray? = null,
    ): RestoreResult =
        withContext(Dispatchers.IO) {
            val previewResult = previewRestoreFromUri(context, uri, sections, passphrase)
            val preview = previewResult.preview
            if (!previewResult.success || preview == null) {
                return@withContext RestoreResult(false, previewResult.message)
            }
            restoreFromPreview(context, preview, RestoreMode.MERGE)
        }

    suspend fun previewRestoreFromUri(
        context: Context,
        uri: Uri,
        sections: Set<BackupSection> = defaultRestoreSections,
        passphrase: CharArray? = null,
    ): RestorePreviewResult =
        withContext(Dispatchers.IO) {
            try {
                // Bounded read — a huge/hostile backup file is rejected rather
                // than materialized whole into memory before validation.
                val input =
                    context.contentResolver.openInputStream(uri)
                        ?: return@withContext RestorePreviewResult(
                            false,
                            context.getString(R.string.backup_restore_could_not_read),
                        )
                val bytes =
                    input.readBytesBounded(PortableBackupCrypto.maxEnvelopeBytes)
                        ?: return@withContext RestorePreviewResult(
                            false,
                            context.getString(R.string.backup_restore_file_too_large),
                        )
                val json =
                    when (val decrypted = PortableBackupCrypto.decrypt(bytes, passphrase)) {
                        PortableBackupCrypto.DecryptionResult.NotEncrypted -> {
                            if (passphrase != null && passphrase.isNotEmpty()) {
                                // The user typed a passphrase expecting an
                                // authenticated file. Silently restoring an
                                // unauthenticated plaintext one instead would
                                // be an integrity downgrade (a swapped file
                                // could inject whitelist entries unnoticed).
                                return@withContext RestorePreviewResult(
                                    false,
                                    context.getString(R.string.backup_restore_not_protected),
                                )
                            }
                            if (bytes.size.toLong() > MAX_IMPORT_FILE_BYTES) {
                                return@withContext RestorePreviewResult(
                                    false,
                                    context.getString(R.string.backup_restore_file_too_large),
                                )
                            }
                            bytes.toString(Charsets.UTF_8)
                        }

                        PortableBackupCrypto.DecryptionResult.PassphraseRequired -> {
                            return@withContext RestorePreviewResult(
                                false,
                                context.getString(R.string.backup_restore_passphrase_required),
                            )
                        }

                        is PortableBackupCrypto.DecryptionResult.Invalid -> {
                            return@withContext RestorePreviewResult(
                                false,
                                decrypted.message(context),
                            )
                        }

                        is PortableBackupCrypto.DecryptionResult.Success -> {
                            decrypted.plaintext.toString(Charsets.UTF_8)
                        }
                    }

                previewRestoreJson(context, json, AppDatabase.getInstance(context).spamDao(), sections)
            } catch (e: Exception) {
                // Don't surface the raw exception text (content URIs, SQLite
                // constraint names) to the UI — log it, show a localized reason.
                Log.w("BackupRestore", "Restore preview failed", e)
                RestorePreviewResult(false, context.getString(R.string.backup_restore_error_generic))
            }
        }

    private fun PortableBackupCrypto.DecryptionResult.Invalid.message(context: Context): String =
        when (reason) {
            PortableBackupCrypto.InvalidReason.TOO_LARGE -> {
                context.getString(R.string.backup_restore_file_too_large)
            }

            PortableBackupCrypto.InvalidReason.UNSUPPORTED_VERSION -> {
                context.getString(R.string.backup_restore_encryption_version_unsupported)
            }

            PortableBackupCrypto.InvalidReason.AUTHENTICATION_FAILED -> {
                context.getString(R.string.backup_restore_decryption_failed)
            }

            PortableBackupCrypto.InvalidReason.INVALID_FORMAT -> {
                context.getString(R.string.backup_restore_encrypted_invalid)
            }
        }

    suspend fun restoreFromPreview(
        context: Context,
        preview: RestorePreview,
        mode: RestoreMode,
    ): RestoreResult =
        withContext(Dispatchers.IO) {
            restoreWithUndo(
                context = context,
                payload = preview.payload,
                mode = mode,
                dao = AppDatabase.getInstance(context).spamDao(),
                repo = SpamRepository.getInstance(context),
                selectedSections = preview.selectedSections,
            )
        }

    /**
     * Restore, taking the selected sections as they stand before a Replace so
     * the result can put them back. A Merge only adds, so it keeps nothing.
     */
    internal suspend fun restoreWithUndo(
        context: Context,
        payload: RestorePayload,
        mode: RestoreMode,
        dao: SpamDao,
        repo: SpamRepository,
        selectedSections: Set<BackupSection>,
    ): RestoreResult =
        // A list refresh or removal reads the subscribed lists and writes them
        // back whole, so one running between this read and the restore's write
        // would drop the lists the restore adds. The lock keeps them apart.
        repo.holdingSyncLock {
            val before =
                if (mode == RestoreMode.REPLACE) {
                    // Uncapped: the snapshot never leaves the device, and a trimmed
                    // log would lose rows on Undo.
                    buildBackup(dao, repo, selectedSections, rowCap = Int.MAX_VALUE)
                        .toUndoPayload(selectedSections)
                } else {
                    null
                }
            // A restore adds the backup's lists to the phone's own and never drops
            // one. Settings write the lists they carry as the whole set, so an
            // Undo or a rollback, which write a snapshot back, take the added ones
            // away again.
            val incoming =
                payload.settings?.let { settings ->
                    val current = repo.readPrefsSnapshot().toBackupSettings().externalBlocklists
                    payload.copy(settings = settings.addingExternalBlocklistsTo(current))
                } ?: payload
            val result = restorePayload(context, incoming, mode, dao, repo, selectedSections)
            if (result.success && before != null) {
                result.copy(undo = RestoreUndo(before, selectedSections))
            } else {
                result
            }
        }

    /** Put back what a Replace overwrote. */
    suspend fun undoRestore(
        context: Context,
        undo: RestoreUndo,
    ): RestoreResult =
        withContext(Dispatchers.IO) {
            undoRestore(context, undo, AppDatabase.getInstance(context).spamDao(), SpamRepository.getInstance(context))
        }

    internal suspend fun undoRestore(
        context: Context,
        undo: RestoreUndo,
        dao: SpamDao,
        repo: SpamRepository,
    ): RestoreResult = repo.holdingSyncLock { restorePayload(context, undo.payload, RestoreMode.REPLACE, dao, repo, undo.sections) }

    /** Reconcile a restore interrupted between its DataStore and Room commits. */
    suspend fun reconcilePendingRestore(context: Context): Boolean =
        withContext(Dispatchers.IO) {
            val dao = AppDatabase.getInstance(context).spamDao()
            reconcilePendingRestore(dao, SpamRepository.getInstance(context)).also {
                RestoreSentinel.markClean(context)
            }
        }

    internal suspend fun reconcilePendingRestore(
        dao: SpamDao,
        repo: SpamRepository,
    ): Boolean {
        val journal = dao.getRestoreJournal() ?: return false
        val settingsJson =
            if (journal.phase == RestoreJournal.PHASE_ROOM_COMMITTED) {
                journal.desiredSettingsJson
            } else {
                journal.beforeSettingsJson
            }
        val settings = checkNotNull(backupSettingsAdapter.fromJson(settingsJson))
        settings.applyTo(repo)
        dao.deleteRestoreJournal()
        repo.invalidateRestoredRuleCaches()
        return true
    }

    internal suspend fun previewRestoreJson(
        context: Context,
        json: String,
        dao: SpamDao,
        sections: Set<BackupSection> = defaultRestoreSections,
    ): RestorePreviewResult =
        when (val validation = validateBackupJson(json, sections)) {
            is RestoreValidation.Invalid -> {
                RestorePreviewResult(false, validation.message(context))
            }

            is RestoreValidation.Valid -> {
                val conflicts = countConflicts(dao, validation.payload)
                val preview =
                    RestorePreview(
                        counts = validation.payload.counts,
                        conflicts = conflicts,
                        backupTimestamp = validation.timestamp,
                        payload = validation.payload,
                        selectedSections = sections,
                    )
                RestorePreviewResult(
                    true,
                    context.getString(
                        R.string.backup_restore_preview_ready,
                        preview.counts.blockedNumbers,
                        preview.counts.whitelistNumbers,
                        preview.counts.wildcardRules,
                        preview.counts.keywordRules,
                        preview.counts.rangeRules,
                        preview.counts.settings,
                        preview.counts.logs,
                    ),
                    preview,
                )
            }
        }

    @Suppress(
        "CyclomaticComplexMethod",
        "LongMethod",
        "LongParameterList",
        "NestedBlockDepth",
        "TooGenericExceptionCaught",
    )
    internal suspend fun restorePayload(
        context: Context,
        payload: RestorePayload,
        mode: RestoreMode,
        dao: SpamDao,
        repo: SpamRepository,
        selectedSections: Set<BackupSection> = defaultRestoreSections,
        settingsWriter: suspend (BackupSettings, SpamRepository) -> Unit = { settings, repository ->
            settings.applyTo(repository)
        },
    ): RestoreResult =
        try {
            var numbersRestored = 0
            var whitelistRestored = 0
            var rulesRestored = 0
            var keywordsRestored = 0
            var rangesRestored = 0
            var logsRestored = 0
            var settingsRestored = 0

            // The singleton Room journal turns the DataStore + Room restore
            // into a recoverable two-phase commit. Startup rolls settings back
            // while PREPARED, or reapplies the desired settings after the Room
            // transaction atomically advances the marker to ROOM_COMMITTED.
            val desiredSettings = payload.settings?.sanitized()
            val prefsBeforeRestore = desiredSettings?.let { repo.readPrefsSnapshot() }
            val settingsBeforeRestore = prefsBeforeRestore?.toBackupSettings()
            // A list the settings drop (an Undo taking back what a restore
            // added) takes its numbers with it, or nothing would refresh them.
            val droppedListSources = prefsBeforeRestore?.droppedExternalBlocklistSources(desiredSettings).orEmpty()
            if (desiredSettings != null && settingsBeforeRestore != null) {
                RestoreSentinel.markDirty(context)
                dao.upsertRestoreJournal(
                    RestoreJournal(
                        phase = RestoreJournal.PHASE_PREPARED,
                        beforeSettingsJson = backupSettingsAdapter.toJson(settingsBeforeRestore),
                        // A file label list's labels go in with the Room rows, and
                        // the journal row has to stay small enough to read back.
                        desiredSettingsJson = backupSettingsAdapter.toJson(desiredSettings.withoutFileLabels()),
                        createdAt = System.currentTimeMillis(),
                    ),
                )
                try {
                    settingsWriter(desiredSettings, repo)
                    settingsRestored = 1
                } catch (settingsFailure: Exception) {
                    rollbackPreparedRestore(settingsBeforeRestore, repo, dao, settingsFailure)
                    throw settingsFailure
                }
            }

            try {
                // Atomic within Room: in REPLACE mode the clear and every
                // re-insert either commit together or roll back together.
                repo.runInTransaction {
                    // Photos and ring sounds aren't in a backup, so a restore that
                    // replaces the trusted list puts them back on the numbers it keeps.
                    val keptMedia =
                        if (mode == RestoreMode.REPLACE && BackupSection.WHITELIST in selectedSections) {
                            dao
                                .getAllWhitelist()
                                .first()
                                .filter { it.photoFile.isNotEmpty() || it.ringFile.isNotEmpty() }
                                .associate { it.number to (it.photoFile to it.ringFile) }
                        } else {
                            emptyMap()
                        }
                    if (mode == RestoreMode.REPLACE) {
                        clearSelectedBackupSections(dao, selectedSections)
                    }
                    droppedListSources.forEach {
                        dao.deleteBySource(it)
                        dao.deleteCallerLabelsBySource(it)
                    }
                    // A label list imported from a file comes with its labels. One the
                    // phone already had keeps its own (its entry carries none).
                    desiredSettings
                        ?.externalBlocklists
                        .orEmpty()
                        .filter { it.url.isBlank() && !it.labels.isNullOrEmpty() }
                        .forEach { list -> repo.restoreFileLabelList(list.fileSubscription(), list.fileLabels()) }

                    // A decision already on this phone for a number wins over the
                    // backup's unless only the backup's is permanent. Replace has
                    // cleared the sections it's replacing, so what's left here
                    // belongs to sections the user kept.
                    val blockedByRestore = HashSet<String>()
                    for (n in payload.blockedNumbers) {
                        val applied =
                            if (n.expiresAt != null) {
                                repo.temporaryBlockNumber(n.number, n.expiresAt, n.type, n.description, keepLocal = true, blockedAt = n.blockedAt)
                            } else {
                                repo.blockNumber(n.number, n.type, n.description, keepLocal = true, blockedAt = n.blockedAt)
                            }
                        // A temp block refused by a local permanent allow (and
                        // vice versa below) must not inflate the success toast.
                        if (applied) {
                            numbersRestored++
                            blockedByRestore += n.number
                        }
                    }

                    // A mark already on this phone keeps its own note.
                    for (m in payload.inboundOnlyNumbers) {
                        if (repo.findInboundOnly(m.number) != null) continue
                        if (repo.markInboundOnly(m.number, m.description, m.addedAt ?: System.currentTimeMillis()) != null) {
                            numbersRestored++
                        }
                    }

                    for (w in payload.whitelistNumbers) {
                        val applied =
                            repo.addToWhitelist(
                                number = w.number,
                                description = w.description,
                                isEmergency = w.isEmergency,
                                expiresAt = w.expiresAt,
                                // A backup from before ranges says 0; that keeps
                                // the block a local entry already covers.
                                rangeDigits = w.rangeDigits.takeIf { it > 0 },
                                // A backup that lists a number both ways ends allowed, as
                                // before: a block this restore just wrote doesn't count
                                // as the phone's own.
                                keepLocal = w.number !in blockedByRestore,
                                // A backup from before names has none; that keeps a local one.
                                name = w.name.takeIf { it.isNotBlank() },
                                reminder = w.reminder.takeIf { it.isNotBlank() },
                            )
                        if (applied) whitelistRestored++
                    }
                    keptMedia.forEach { (number, media) -> repo.restoreTrustedMedia(number, media.first, media.second) }

                    // A rule that has ended since the backup doesn't replace the same
                    // rule still running here.
                    val restoredAt = System.currentTimeMillis()
                    val runningWildcards = dao.getActiveWildcardRules().filterNot { it.isExpired(restoredAt) }.mapTo(HashSet()) { it.pattern }
                    val runningRanges = dao.getActiveHashWildcardRules().filterNot { it.isExpired(restoredAt) }.mapTo(HashSet()) { it.pattern }

                    for (r in payload.wildcardRules) {
                        if (r.expiresAt != null && r.expiresAt <= restoredAt && r.pattern in runningWildcards) continue
                        dao.insertWildcardRule(
                            WildcardRule(
                                pattern = r.pattern,
                                isRegex = r.isRegex,
                                description = r.description,
                                enabled = r.enabled,
                                scheduleDays = r.scheduleDays,
                                scheduleStartHour = r.scheduleStartHour,
                                scheduleEndHour = r.scheduleEndHour,
                                expiresAt = r.expiresAt,
                            ),
                        )
                        rulesRestored++
                    }

                    for (k in payload.keywordRules) {
                        dao.insertKeywordRule(
                            SmsKeywordRule(
                                keyword = k.keyword,
                                caseSensitive = k.caseSensitive,
                                description = k.description,
                                enabled = k.enabled,
                                scheduleDays = k.scheduleDays,
                                scheduleStartHour = k.scheduleStartHour,
                                scheduleEndHour = k.scheduleEndHour,
                                ignoreAccents = k.ignoreAccents,
                            ),
                        )
                        keywordsRestored++
                    }

                    for (r in payload.rangeRules) {
                        if (r.expiresAt != null && r.expiresAt <= restoredAt && r.pattern in runningRanges) continue
                        dao.insertHashWildcardRule(
                            HashWildcardRule(
                                pattern = r.pattern,
                                description = r.description,
                                enabled = r.enabled,
                                scheduleDays = r.scheduleDays,
                                scheduleStartHour = r.scheduleStartHour,
                                scheduleEndHour = r.scheduleEndHour,
                                expiresAt = r.expiresAt,
                            ),
                        )
                        rangesRestored++
                    }

                    // Rows without a logKey escape the unique-index dedupe
                    // (SQLite unique indexes treat NULLs as distinct), so
                    // restoring the same pre-logKey backup twice would
                    // duplicate every legacy log row. Skip fallback-key
                    // matches, mirroring the preview's conflict counting;
                    // keyed rows keep REPLACE semantics via the index.
                    val existingLogKeys =
                        if (payload.logs.any { it.logKey.isNullOrBlank() }) {
                            dao.getBlockedCallConflictKeysSync().toHashSet()
                        } else {
                            emptySet()
                        }
                    for (log in payload.logs) {
                        if (log.logKey.isNullOrBlank() && log.conflictKey in existingLogKeys) continue
                        dao.insertBlockedCall(
                            BlockedCall(
                                number = log.number,
                                timestamp = log.timestamp,
                                type = log.type,
                                wasBlocked = log.wasBlocked,
                                isCall = log.isCall,
                                smsBody = log.smsBody,
                                matchReason = log.matchReason,
                                reasonCode = BlockReasonCode.fromStored(log.reasonCode.ifBlank { log.matchReason }),
                                confidence = log.confidence,
                                logKey = log.logKey,
                                ruleId = log.ruleId,
                                pipelineDiagnostic = log.pipelineDiagnostic,
                                origid = sanitizeOrigid(log.origid),
                                simLabel = sanitizeSimLabel(log.simLabel),
                            ),
                        )
                        logsRestored++
                    }

                    if (desiredSettings != null) {
                        dao.updateRestoreJournalPhase(RestoreJournal.PHASE_ROOM_COMMITTED)
                    }
                }
            } catch (roomFailure: Exception) {
                settingsBeforeRestore?.let { settings ->
                    rollbackPreparedRestore(settings, repo, dao, roomFailure)
                }
                throw roomFailure
            }

            if (desiredSettings != null) dao.deleteRestoreJournal()

            repo.invalidateRestoredRuleCaches()

            RestoreResult(
                true,
                context.getString(
                    if (mode == RestoreMode.REPLACE) {
                        R.string.backup_restore_success_replace
                    } else {
                        R.string.backup_restore_success_merge
                    },
                    numbersRestored,
                    whitelistRestored,
                    rulesRestored,
                    keywordsRestored,
                    rangesRestored,
                    settingsRestored,
                    logsRestored,
                ),
            )
        } catch (e: Exception) {
            Log.w("BackupRestore", "Restore failed", e)
            RestoreResult(false, context.getString(R.string.backup_restore_error_generic))
        }

    private suspend fun rollbackPreparedRestore(
        settingsBeforeRestore: BackupSettings,
        repo: SpamRepository,
        dao: SpamDao,
        failure: Exception,
    ) {
        runCatching {
            settingsBeforeRestore.applyTo(repo)
            dao.deleteRestoreJournal()
        }.exceptionOrNull()?.let(failure::addSuppressed)
    }

    internal fun validateBackupJson(
        json: String,
        sections: Set<BackupSection> = defaultRestoreSections,
    ): RestoreValidation =
        try {
            validateBackupForRestore(backupFromJson(json), sections)
        } catch (_: Exception) {
            RestoreValidation.Invalid(RestoreFailure.INVALID_FORMAT)
        }

    @Suppress("ReturnCount")
    internal fun validateBackupForRestore(
        backup: Backup?,
        sections: Set<BackupSection> = defaultRestoreSections,
    ): RestoreValidation {
        if (backup == null) return RestoreValidation.Invalid(RestoreFailure.INVALID_FORMAT)
        if (backup.app != "CallShield") return RestoreValidation.Invalid(RestoreFailure.WRONG_APP)
        if (backup.version !in OLDEST_SUPPORTED_VERSION..CURRENT_BACKUP_VERSION) {
            return RestoreValidation.Invalid(RestoreFailure.UNSUPPORTED_VERSION, backup.version)
        }
        if (backup.rawItemCount() == 0L) {
            return RestoreValidation.Invalid(RestoreFailure.EMPTY)
        }
        if (backup.rawItemCount() > MAX_BACKUP_RESTORE_ROWS.toLong()) {
            return RestoreValidation.Invalid(RestoreFailure.TOO_MANY_ITEMS)
        }

        val payload = backup.toRestorePayload(sections)
        if (payload.counts.total == 0) {
            return RestoreValidation.Invalid(RestoreFailure.NO_VALID_ITEMS)
        }
        return RestoreValidation.Valid(payload, backup.timestamp)
    }

    internal fun backupToJson(backup: Backup): String = moshi.adapter(Backup::class.java).toJson(backup.asWritten())

    internal fun backupFromJson(json: String): Backup? = moshi.adapter(Backup::class.java).fromJson(json)?.withEndingRulesTogether()

    /** This backup as a file holds it, with what an older app would misread out of its reach. */
    private fun Backup.asWritten(): Backup = withLabelListLinksMoved().withEndingRulesApart()

    private fun Backup.withEndingRulesApart(): Backup =
        copy(
            wildcardRules = wildcardRules.filter { it.expiresAt == null },
            rangeRules = rangeRules.filter { it.expiresAt == null },
            endingWildcardRules = wildcardRules.filter { it.expiresAt != null },
            endingRangeRules = rangeRules.filter { it.expiresAt != null },
        )

    /** One of these without its end date is dropped, since it was never meant to stay. */
    private fun Backup.withEndingRulesTogether(): Backup =
        copy(
            wildcardRules = wildcardRules + endingWildcardRules.filter { it.expiresAt != null },
            rangeRules = rangeRules + endingRangeRules.filter { it.expiresAt != null },
            endingWildcardRules = emptyList(),
            endingRangeRules = emptyList(),
        )

    /**
     * Adds rows this device wrote itself back without the import checks, the
     * way an Undo does (see [toUndoPayload]).
     */
    internal suspend fun restoreOwnRows(
        context: Context,
        backup: Backup,
        dao: SpamDao,
        repo: SpamRepository,
        sections: Set<BackupSection>,
    ): RestoreResult = restorePayload(context, backup.toUndoPayload(sections), RestoreMode.MERGE, dao, repo, sections)

    /** These settings with each label list imported from a file carrying its labels. */
    private suspend fun BackupSettings.withFileLabelLists(dao: SpamDao): BackupSettings =
        copy(
            externalBlocklists =
                externalBlocklists?.map { list ->
                    if (list.url.isNotBlank()) {
                        list
                    } else {
                        list.copy(
                            labels =
                                dao
                                    .getCallerLabelsBySource(ExternalBlocklistSubscription.sourceFor(list.id))
                                    .map { BackupCallerLabel(it.number, it.label, it.category) },
                        )
                    }
                },
        )

    /**
     * This backup as a file holds it: a label list's link moves to
     * [BackupExternalBlocklist.labelListUrl], out of an older app's reach.
     * Reading a backup puts it back (see sanitizeExternalBlocklists).
     */
    private fun Backup.withLabelListLinksMoved(): Backup {
        val current = settings ?: return this
        val lists = current.externalBlocklists ?: return this
        if (lists.none { it.kind == ExternalBlocklistSubscription.KIND_LABELS && it.url.isNotBlank() }) return this
        val moved =
            lists.map { list ->
                if (list.kind == ExternalBlocklistSubscription.KIND_LABELS && list.url.isNotBlank()) {
                    list.copy(url = "", labelListUrl = list.url)
                } else {
                    list
                }
            }
        return copy(settings = current.copy(externalBlocklists = moved))
    }

    private fun BackupSettings.withoutFileLabels(): BackupSettings =
        if (externalBlocklists.orEmpty().none { it.labels != null }) {
            this
        } else {
            copy(externalBlocklists = externalBlocklists?.map { it.copy(labels = null) })
        }

    private fun BackupExternalBlocklist.fileSubscription() =
        ExternalBlocklistSubscription(
            id = id,
            label = label,
            url = "",
            kind = ExternalBlocklistSubscription.KIND_LABELS,
            format = format,
        )

    private fun BackupExternalBlocklist.fileLabels(): List<CallerLabel> = labels.orEmpty().map { CallerLabel(number = it.number, label = it.label, category = it.category, source = "") }

    private fun Backup.rawItemCount(): Long =
        blockedNumbers.size.toLong() +
            inboundOnlyNumbers.size +
            whitelistNumbers.size +
            wildcardRules.size +
            keywordRules.size +
            rangeRules.size +
            logs.size +
            if (settings != null) 1 else 0

    private fun Backup.toRestorePayload(
        sections: Set<BackupSection>,
    ): RestorePayload = toRestorePayload(sections, System.currentTimeMillis())

    /**
     * This device's own rows, as they are. The import checks would drop a
     * hidden caller's log entries and short numbers the user blocked, and an
     * Undo has to put those back too.
     */
    private fun Backup.toUndoPayload(sections: Set<BackupSection>): RestorePayload =
        RestorePayload(
            blockedNumbers = if (BackupSection.BLOCKED_NUMBERS in sections) blockedNumbers else emptyList(),
            whitelistNumbers = if (BackupSection.WHITELIST in sections) whitelistNumbers else emptyList(),
            wildcardRules = if (BackupSection.WILDCARD_RULES in sections) wildcardRules else emptyList(),
            keywordRules = if (BackupSection.KEYWORD_RULES in sections) keywordRules else emptyList(),
            rangeRules = if (BackupSection.RANGE_RULES in sections) rangeRules else emptyList(),
            settings = if (BackupSection.SETTINGS in sections) settings else null,
            logs = if (BackupSection.LOGS in sections) logs else emptyList(),
            inboundOnlyNumbers = if (BackupSection.BLOCKED_NUMBERS in sections) inboundOnlyNumbers else emptyList(),
        )

    private fun Backup.toRestorePayload(
        sections: Set<BackupSection>,
        nowMillis: Long,
    ): RestorePayload =
        RestorePayload(
            blockedNumbers =
                if (BackupSection.BLOCKED_NUMBERS in sections) {
                    blockedNumbers.mapNotNull { it.sanitized(nowMillis) }
                } else {
                    emptyList()
                },
            inboundOnlyNumbers =
                if (BackupSection.BLOCKED_NUMBERS in sections) {
                    inboundOnlyNumbers.mapNotNull { it.sanitized() }
                } else {
                    emptyList()
                },
            whitelistNumbers =
                if (BackupSection.WHITELIST in sections) {
                    whitelistNumbers.mapNotNull { it.sanitized(nowMillis) }
                } else {
                    emptyList()
                },
            wildcardRules =
                if (BackupSection.WILDCARD_RULES in sections) {
                    wildcardRules.mapNotNull { rule ->
                        val trimmedPattern = rule.pattern.trim()
                        if (trimmedPattern.isBlank()) return@mapNotNull null
                        BackupWildcard(
                            pattern = trimmedPattern,
                            isRegex = rule.isRegex,
                            description = rule.description.trim(),
                            enabled = rule.enabled,
                            scheduleDays = sanitizeScheduleDays(rule.scheduleDays),
                            scheduleStartHour = sanitizeScheduleHour(rule.scheduleStartHour),
                            scheduleEndHour = sanitizeScheduleHour(rule.scheduleEndHour),
                            expiresAt = sanitizeRuleEnd(rule.expiresAt),
                        )
                    }
                } else {
                    emptyList()
                },
            keywordRules =
                if (BackupSection.KEYWORD_RULES in sections) {
                    keywordRules.mapNotNull { rule ->
                        val trimmedKeyword = rule.keyword.trim()
                        if (trimmedKeyword.isBlank()) return@mapNotNull null
                        BackupKeyword(
                            keyword = trimmedKeyword,
                            caseSensitive = rule.caseSensitive,
                            description = rule.description.trim(),
                            enabled = rule.enabled,
                            scheduleDays = sanitizeScheduleDays(rule.scheduleDays),
                            scheduleStartHour = sanitizeScheduleHour(rule.scheduleStartHour),
                            scheduleEndHour = sanitizeScheduleHour(rule.scheduleEndHour),
                            ignoreAccents = rule.ignoreAccents,
                        )
                    }
                } else {
                    emptyList()
                },
            rangeRules =
                if (BackupSection.RANGE_RULES in sections) {
                    rangeRules.mapNotNull { rule ->
                        val trimmedPattern = rule.pattern.trim()
                        if (trimmedPattern.isBlank()) return@mapNotNull null
                        BackupRangeRule(
                            pattern = trimmedPattern,
                            description = rule.description.trim(),
                            enabled = rule.enabled,
                            scheduleDays = sanitizeScheduleDays(rule.scheduleDays),
                            scheduleStartHour = sanitizeScheduleHour(rule.scheduleStartHour),
                            scheduleEndHour = sanitizeScheduleHour(rule.scheduleEndHour),
                            expiresAt = sanitizeRuleEnd(rule.expiresAt),
                        )
                    }
                } else {
                    emptyList()
                },
            settings = if (BackupSection.SETTINGS in sections) settings?.sanitized() else null,
            logs =
                if (BackupSection.LOGS in sections) {
                    logs.mapNotNull { log ->
                        val normalizedNumber = normalizeImportedLogIdentity(log.number) ?: return@mapNotNull null
                        BackupLogEntry(
                            number = normalizedNumber,
                            timestamp = log.timestamp.coerceAtLeast(0L),
                            type = log.type.trim().ifBlank { "unknown" },
                            wasBlocked = log.wasBlocked,
                            isCall = log.isCall,
                            smsBody = log.smsBody,
                            matchReason = log.matchReason.trim(),
                            reasonCode = BlockReasonCode.fromStored(log.reasonCode.ifBlank { log.matchReason }).wireValue,
                            confidence = log.confidence.coerceIn(0, 100),
                            logKey = log.logKey?.trim()?.ifBlank { null },
                            ruleId = log.ruleId,
                            pipelineDiagnostic =
                                log.pipelineDiagnostic
                                    ?.trim()
                                    ?.take(512)
                                    ?.ifBlank { null },
                            origid = sanitizeOrigid(log.origid),
                            simLabel = sanitizeSimLabel(log.simLabel),
                        )
                    }
                } else {
                    emptyList()
                },
        )

    private fun BackupNumber.sanitized(nowMillis: Long): BackupNumber? {
        val normalizedNumber =
            if (expiresAt == null || expiresAt > nowMillis) normalizeImportedNumber(number) else null
        return normalizedNumber?.let {
            copy(
                number = it,
                type = type.trim().ifBlank { "unknown" },
                description = description.trim(),
                // A time from the future would pin the row to the top of the newest-first sort.
                blockedAt = blockedAt?.takeIf { time -> time in 1..nowMillis },
            )
        }
    }

    /** A mark needs a full number, and an emergency line never takes one. */
    private fun BackupInboundOnly.sanitized(): BackupInboundOnly? {
        val normalizedNumber = normalizeImportedNumber(number) ?: return null
        if (!InboundOnlyNumber.canMark(normalizedNumber) || EmergencyNumberFloor.isProtected(normalizedNumber)) return null
        return copy(number = normalizedNumber, description = description.trim(), addedAt = addedAt?.takeIf { it > 0L })
    }

    private fun BackupWhitelist.sanitized(nowMillis: Long): BackupWhitelist? {
        val normalizedNumber =
            if (expiresAt == null || expiresAt > nowMillis) normalizeImportedNumber(number) else null
        return normalizedNumber?.let {
            copy(
                number = it,
                description = description.trim(),
                rangeDigits = rangeDigits.takeIf { digits -> digits in WhitelistEntry.RANGE_DIGIT_OPTIONS } ?: 0,
                // A database rescue carries names still sealed; trimming one to a
                // name's length would leave it unopenable.
                name = if (PrivateText.isSealed(name)) name else CallerDisplayName.sanitize(name),
                reminder = if (PrivateText.isSealed(reminder)) reminder else TrustedReminder.sanitize(reminder),
            )
        }
    }

    private suspend fun countConflicts(
        dao: SpamDao,
        payload: RestorePayload,
    ): RestoreCounts {
        // Only read each existing table when the payload actually has rows for
        // it — a settings-only restore preview must not query anything. Logs use
        // the conflict-key projection so restore never materializes full rows
        // (which carry SMS bodies) on a heavy-spam device.
        // A backup's block meets a local allow too (and the other way round),
        // which the restore leaves in place, so either table is read for both.
        val hasNumbers = payload.blockedNumbers.isNotEmpty() || payload.whitelistNumbers.isNotEmpty()
        val existingBlocks =
            if (!hasNumbers) emptySet() else dao.getUserBlockedNumbersSync().map { it.number }.toSet()
        val existingWhitelist =
            if (!hasNumbers) {
                emptySet()
            } else {
                dao
                    .getAllWhitelist()
                    .first()
                    .map { it.number }
                    .toSet()
            }
        val existingWildcards =
            if (payload.wildcardRules.isEmpty()) {
                emptySet()
            } else {
                dao
                    .getAllWildcardRules()
                    .first()
                    .map { it.pattern to it.isRegex }
                    .toSet()
            }
        val existingKeywords =
            if (payload.keywordRules.isEmpty()) {
                emptySet()
            } else {
                dao
                    .getAllKeywordRules()
                    .first()
                    .map { it.keyword to it.caseSensitive }
                    .toSet()
            }
        val existingRanges =
            if (payload.rangeRules.isEmpty()) {
                emptySet()
            } else {
                dao
                    .getAllHashWildcardRules()
                    .first()
                    .map { it.pattern }
                    .toSet()
            }
        val existingLogs =
            if (payload.logs.isEmpty()) emptySet() else dao.getBlockedCallConflictKeysSync().toSet()
        val existingInboundOnly =
            if (payload.inboundOnlyNumbers.isEmpty()) emptySet() else dao.getInboundOnlyNumbers().map { it.number }.toSet()

        return RestoreCounts(
            blockedNumbers =
                payload.blockedNumbers.count { it.number in existingBlocks || it.number in existingWhitelist } +
                    payload.inboundOnlyNumbers.count { it.number in existingInboundOnly },
            whitelistNumbers = payload.whitelistNumbers.count { it.number in existingWhitelist || it.number in existingBlocks },
            wildcardRules = payload.wildcardRules.count { (it.pattern to it.isRegex) in existingWildcards },
            keywordRules = payload.keywordRules.count { (it.keyword to it.caseSensitive) in existingKeywords },
            rangeRules = payload.rangeRules.count { it.pattern in existingRanges },
            settings = if (payload.settings != null) 1 else 0,
            logs = payload.logs.count { it.conflictKey in existingLogs },
        )
    }

    private suspend fun clearSelectedBackupSections(
        dao: SpamDao,
        sections: Set<BackupSection>,
    ) {
        if (BackupSection.BLOCKED_NUMBERS in sections) {
            dao.clearUserBlockFlagsOnSyncedNumbers()
            dao.deleteUserOwnedBlockedNumbers()
            dao.clearInboundOnly()
        }
        if (BackupSection.WHITELIST in sections) dao.clearWhitelist()
        if (BackupSection.WILDCARD_RULES in sections) dao.clearWildcardRules()
        if (BackupSection.RANGE_RULES in sections) dao.clearHashWildcardRules()
        if (BackupSection.KEYWORD_RULES in sections) dao.clearKeywordRules()
        if (BackupSection.LOGS in sections) dao.clearCallLog()
    }

    @Suppress("LongMethod")
    private suspend fun BackupSettings.applyTo(repo: SpamRepository) {
        val sanitized = sanitized()
        repo.editPreferences { preferences ->
            sanitized.writeTo(preferences)
        }
    }

    private val BackupLogEntry.conflictKey: String
        get() = logKey?.takeIf { it.isNotBlank() } ?: "$number|$timestamp|$isCall"

    private val BlockedCall.conflictKey: String
        get() = logKey?.takeIf { it.isNotBlank() } ?: "$number|$timestamp|$isCall"

    /** A SIM's name as one short line, or null. A backup file can hold anything. */
    private fun sanitizeSimLabel(value: String?): String? =
        value
            ?.replace(whitespaceRun, " ")
            ?.trim()
            ?.take(MAX_SIM_LABEL_LEN)
            ?.trim()
            ?.ifEmpty { null }

    internal fun sanitizeOrigid(value: String?): String? {
        val trimmed = value?.trim() ?: return null
        return runCatching { UUID.fromString(trimmed) }
            .getOrNull()
            ?.toString()
            ?.takeIf { it.equals(trimmed, ignoreCase = true) }
    }

    private fun RestoreValidation.Invalid.message(context: Context): String =
        when (failure) {
            RestoreFailure.INVALID_FORMAT -> {
                context.getString(R.string.backup_restore_invalid_format)
            }

            RestoreFailure.WRONG_APP -> {
                context.getString(R.string.backup_restore_wrong_app)
            }

            RestoreFailure.UNSUPPORTED_VERSION -> {
                context.getString(R.string.backup_restore_unsupported_version, version ?: -1)
            }

            RestoreFailure.EMPTY -> {
                context.getString(R.string.backup_restore_no_data)
            }

            RestoreFailure.TOO_MANY_ITEMS -> {
                context.getString(R.string.backup_restore_too_many_items, MAX_BACKUP_RESTORE_ROWS)
            }

            RestoreFailure.NO_VALID_ITEMS -> {
                context.getString(R.string.backup_restore_no_valid_items)
            }
        }

    private fun normalizeImportedNumber(rawNumber: String): String? {
        val trimmed = rawNumber.trim()
        val digits = filterAsciiDigits(trimmed)
        if (digits.length !in MIN_IMPORTED_DIGITS..15) {
            return null
        }
        return if (trimmed.startsWith("+")) "+$digits" else digits
    }

    /**
     * Log-row sender identity. Unlike [normalizeImportedNumber], accepts a
     * non-numeric alphanumeric sender ID (e.g. "BANK-ALERT") or a hashed opaque
     * sender — these are legitimate `call_log.number` values that a phone-number
     * normalizer would drop, silently losing SMS history on a backup round-trip.
     * Length-capped so a hostile backup can't inject an oversized string;
     * malformed pure-digit strings still fall through to null.
     */
    private fun normalizeImportedLogIdentity(rawNumber: String): String? {
        normalizeImportedNumber(rawNumber)?.let { return it }
        val trimmed = rawNumber.trim()
        val hasNonDigit = trimmed.any { it !in '0'..'9' && it != '+' }
        return if (trimmed.isNotBlank() && hasNonDigit) trimmed.take(MAX_LOG_IDENTITY_LEN) else null
    }

    /**
     * Reject corrupt schedule values from a hostile or malformed backup.
     * Only the low 7 bits are meaningful (one per weekday); anything else
     * is silently zeroed so the restored rule falls back to "always active"
     * rather than getting a surprising gated schedule.
     */
    private fun sanitizeScheduleDays(raw: Int): Int = raw and 0b1111111

    internal fun sanitizeScheduleHour(raw: Int): Int = raw.coerceIn(0, 23)

    /** A date past any clock is brought in range, so a rule that had ended stays ended and one that hadn't still ends. */
    private fun sanitizeRuleEnd(raw: Long?): Long? = raw?.coerceIn(1L, LAST_RULE_END)
}
