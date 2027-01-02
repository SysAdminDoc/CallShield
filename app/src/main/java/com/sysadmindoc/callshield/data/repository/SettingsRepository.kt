package com.sysadmindoc.callshield.data.repository

import android.os.Build
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.squareup.moshi.Types
import com.sysadmindoc.callshield.BuildConfig
import com.sysadmindoc.callshield.data.AppUpdateState
import com.sysadmindoc.callshield.data.AppUpdateStatus
import com.sysadmindoc.callshield.data.BlockingProfiles
import com.sysadmindoc.callshield.data.CallCategory
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy
import com.sysadmindoc.callshield.data.CallbackDetector
import com.sysadmindoc.callshield.data.CategoryCallAction
import com.sysadmindoc.callshield.data.CategoryCallPolicy
import com.sysadmindoc.callshield.data.CommunityReportHistory
import com.sysadmindoc.callshield.data.CommunityReportLedger
import com.sysadmindoc.callshield.data.ContactGroupCatalog
import com.sysadmindoc.callshield.data.HardBlockStyle
import com.sysadmindoc.callshield.data.InternationalCalls
import com.sysadmindoc.callshield.data.JsonMoshi
import com.sysadmindoc.callshield.data.LockScreenCallSettings
import com.sysadmindoc.callshield.data.MeetingModeRegistry
import com.sysadmindoc.callshield.data.MessageCapabilitySource
import com.sysadmindoc.callshield.data.MessageCapabilityStatus
import com.sysadmindoc.callshield.data.MessengerCallDefaults
import com.sysadmindoc.callshield.data.NotificationScreeningSources
import com.sysadmindoc.callshield.data.RegionRules
import com.sysadmindoc.callshield.data.RegulatoryPrefix
import com.sysadmindoc.callshield.data.SeniorCareSettings
import com.sysadmindoc.callshield.data.SettingsPin
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.VerifiedCallTrust
import com.sysadmindoc.callshield.data.model.AppReleaseNotice
import com.sysadmindoc.callshield.data.model.ExternalBlocklistSubscription
import com.sysadmindoc.callshield.data.model.HotDataHealth
import com.sysadmindoc.callshield.data.model.HotDataHealthUpdate
import com.sysadmindoc.callshield.data.remote.FeedMirror
import com.sysadmindoc.callshield.domain.model.BlocklistSort
import com.sysadmindoc.callshield.service.AnswerHangUpController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private val validAppThemes = setOf("system", "light", "graphite", "amoled")

internal fun sanitizeAppTheme(value: String?): String = value?.takeIf(validAppThemes::contains) ?: "amoled"

/** The call time limit as saved, with anything out of range read as its default. */
internal fun Preferences.callTimeLimitSettings(): CallTimeLimitPolicy.Settings =
    CallTimeLimitPolicy.Settings(
        enabled = this[SpamRepository.KEY_CALL_TIME_LIMIT] ?: false,
        minutes = CallTimeLimitPolicy.clampMinutes(this[SpamRepository.KEY_CALL_TIME_LIMIT_MINUTES]),
        scope = CallTimeLimitPolicy.Scope.fromStorageKey(this[SpamRepository.KEY_CALL_TIME_LIMIT_SCOPE]),
        strictUnknown = this[SpamRepository.KEY_CALL_TIME_LIMIT_STRICT_UNKNOWN] ?: false,
        ringTimeout = this[SpamRepository.KEY_OUTGOING_RING_TIMEOUT] ?: false,
        ringTimeoutSeconds = CallTimeLimitPolicy.clampRingTimeoutSeconds(this[SpamRepository.KEY_OUTGOING_RING_TIMEOUT_SECONDS]),
        trustedPerson =
            CallTimeLimitPolicy.trustedPerson(
                this[SpamRepository.KEY_TRUSTED_PERSON_NAME],
                this[SpamRepository.KEY_TRUSTED_PERSON_NUMBER],
            ),
    )

/**
 * A missing theme key has meant different themes: AMOLED up to v1.7.29, Light
 * from v1.7.37 to v1.8.1 (which also saved a chosen Light as a missing key), and
 * AMOLED again now. On the first open after the update, an install with no saved
 * theme keeps the one it last drew, from the theme cache: v1.7.37 and later
 * write it on every start, and v1.7.29 wrote it on every change. With nothing
 * cached (a fresh install) the key stays missing and reads as AMOLED.
 */
internal class KeepShownThemeOnUpgrade(
    private val lastShownTheme: () -> String?,
) : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean = currentData[SpamRepository.KEY_THEME_DEFAULT_SETTLED] != true

    override suspend fun migrate(currentData: Preferences): Preferences =
        currentData.toMutablePreferences().apply {
            if (currentData[SpamRepository.KEY_APP_THEME] == null) {
                lastShownTheme()?.takeIf(validAppThemes::contains)?.let { this[SpamRepository.KEY_APP_THEME] = it }
            }
            this[SpamRepository.KEY_THEME_DEFAULT_SETTLED] = true
        }

    override suspend fun cleanUp() = Unit
}

/**
 * A certificate trust failure only describes the build that saw it: its pins
 * failed. After an update the new pins have not been tried yet, and a sync that
 * finds the data unchanged downloads nothing to try them on, so an old record
 * would otherwise keep telling the updated app to update.
 */
internal fun feedTrustFailureFor(
    failedAt: Long?,
    failedVersion: Int?,
    currentVersion: Int,
): Long = if (failedAt != null && failedVersion == currentVersion) failedAt else 0L

@Suppress("TooManyFunctions")
class SettingsRepository(
    private val dataStore: DataStore<Preferences>,
    private val privateDataStore: DataStore<Preferences>,
    private val homeRegions: () -> List<String> = { emptyList() },
    private val defaultSmsPackage: () -> String? = { null },
) {
    private companion object {
        const val DEFAULT_TIME_BLOCK_START = 22
        const val DEFAULT_TIME_BLOCK_END = 7
        const val DEFAULT_FREQUENCY_THRESHOLD = 3
        const val DEFAULT_CLEANUP_DAYS = 30
        const val MAX_DISMISSED_RULE_CONFLICTS = 256
    }

    private val externalBlocklistAdapter =
        JsonMoshi.shared
            .adapter<List<ExternalBlocklistSubscription>>(
                Types.newParameterizedType(
                    List::class.java,
                    ExternalBlocklistSubscription::class.java,
                ),
            )

    private val shardHashesAdapter =
        JsonMoshi.shared
            .adapter<Map<String, String>>(
                Types.newParameterizedType(
                    Map::class.java,
                    String::class.java,
                    String::class.java,
                ),
            )

    val blockCallsEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_BLOCK_CALLS] ?: true }
    val trendingNumbers: Flow<Set<String>> =
        dataStore.data.map { prefs ->
            val appliedAt = prefs[SpamRepository.KEY_TRENDING_APPLIED_AT]
            if (appliedAt != null && System.currentTimeMillis() - appliedAt <= SpamRepository.HOT_ROW_TTL_MS) {
                prefs[SpamRepository.KEY_TRENDING_NUMBERS].orEmpty()
            } else {
                emptySet()
            }
        }
    val blockSmsEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_BLOCK_SMS] ?: true }
    val blockUnknownEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_BLOCK_UNKNOWN] ?: false }
    val stirShakenEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_STIR_SHAKEN] ?: true }
    val stirTrustedAllowEnabled: Flow<Boolean> =
        dataStore.data.map { VerifiedCallTrust.isOn(it, homeRegions) }
    val contactVerifyWarningEnabled: Flow<Boolean> =
        dataStore.data.map { it[SpamRepository.KEY_CONTACT_VERIFY_WARNING] ?: true }
    val autoMuteLowConfidenceEnabled: Flow<Boolean> =
        dataStore.data.map { it[SpamRepository.KEY_AUTOMUTE_LOW_CONFIDENCE] ?: false }
    val neighborSpoofEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_NEIGHBOR_SPOOF] ?: true }
    val heuristicsEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_HEURISTICS] ?: true }
    val smsContentEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_SMS_CONTENT] ?: true }
    val smsBurstEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_SMS_BURST] ?: true }
    val urlStripQueryEnabled: Flow<Boolean> =
        dataStore.data.map { it[SpamRepository.KEY_URL_STRIP_QUERY] ?: true }
    val remoteUrlLookupEnabled: Flow<Boolean> =
        dataStore.data.map { it[SpamRepository.KEY_REMOTE_URL_LOOKUP] ?: false }
    val liveCallerEnrichmentEnabled: Flow<Boolean> =
        dataStore.data.map { it[SpamRepository.KEY_LIVE_CALLER_ENRICHMENT] ?: false }
    val phoneBlockLookupEnabled: Flow<Boolean> =
        dataStore.data.map { it[SpamRepository.KEY_PHONEBLOCK_LOOKUP] ?: false }
    val contactWhitelistEnabled: Flow<Boolean> =
        dataStore.data.map { it[SpamRepository.KEY_CONTACT_WHITELIST] ?: true }
    val contactsOnlyEnabled: Flow<Boolean> =
        dataStore.data.map { it[SpamRepository.KEY_CONTACTS_ONLY] ?: false }
    val selectedContactGroups: Flow<Set<String>> =
        dataStore.data.map {
            it[SpamRepository.KEY_SELECTED_CONTACT_GROUPS]
                ?.let(ContactGroupCatalog::preserveScope)
                .orEmpty()
        }
    val outgoingRiskWarningEnabled: Flow<Boolean> =
        dataStore.data.map { it[SpamRepository.KEY_OUTGOING_RISK_WARNING] ?: false }
    val outgoingCallHoldEnabled: Flow<Boolean> =
        dataStore.data.map { it[SpamRepository.KEY_OUTGOING_CALL_HOLD] ?: false }
    val remoteControlAppWarningEnabled: Flow<Boolean> =
        dataStore.data.map { it[SpamRepository.KEY_REMOTE_CONTROL_APP_WARNING] ?: true }
    val regionBlockEnabled: Flow<Boolean> =
        dataStore.data.map { it[SpamRepository.KEY_REGION_BLOCK] ?: false }
    val enabledRegulatoryPrefixes: Flow<Set<RegulatoryPrefix>> =
        dataStore.data.map { prefs -> RegulatoryPrefix.entries.filterTo(mutableSetOf()) { it.isOn(prefs, homeRegions) } }
    val meetingModeEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_MEETING_MODE] ?: false }
    val meetingModeCalendar: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_MEETING_MODE_CALENDAR] ?: false }
    val seniorCare: Flow<SeniorCareSettings> = dataStore.data.map { SeniorCareSettings.from(it) }
    val lockScreenCall: Flow<LockScreenCallSettings> = dataStore.data.map { LockScreenCallSettings.from(it) }
    val expectingCallUntil: Flow<Long> = dataStore.data.map { it[SpamRepository.KEY_EXPECTING_CALL_UNTIL] ?: 0L }
    val meetingModeApps: Flow<Set<String>> =
        dataStore.data.map { prefs ->
            prefs[SpamRepository.KEY_MEETING_MODE_APPS].orEmpty().filterTo(linkedSetOf()) { it in MeetingModeRegistry.MEETING_APPS }
        }
    val allowedRegions: Flow<Set<String>> =
        dataStore.data.map { RegionRules.normalizeRegionCodes(it[SpamRepository.KEY_ALLOWED_REGIONS].orEmpty()) }
    val blockInternationalEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_BLOCK_INTERNATIONAL] ?: false }
    val internationalAllowed: Flow<Set<String>> =
        dataStore.data.map { InternationalCalls.normalizeAllowed(it[SpamRepository.KEY_INTERNATIONAL_ALLOWED].orEmpty()) }
    val cnapBlockPatterns: Flow<Set<String>> =
        dataStore.data.map { RegionRules.normalizeNamePatterns(it[SpamRepository.KEY_CNAP_BLOCK_PATTERNS].orEmpty()) }
    val categoryCallActions: Flow<Map<CallCategory, CategoryCallAction>> =
        dataStore.data.map { CategoryCallPolicy.decode(it[SpamRepository.KEY_CATEGORY_CALL_ACTIONS].orEmpty()) }
    val dbPrefixExpansionEnabled: Flow<Boolean> =
        dataStore.data.map { it[SpamRepository.KEY_DB_PREFIX_EXPANSION] ?: false }
    val dbPrefixMinMatches: Flow<Int> =
        dataStore.data.map { (it[SpamRepository.KEY_DB_PREFIX_MIN_MATCHES] ?: DB_PREFIX_MIN_MATCHES_DEFAULT).coerceDbPrefixMinMatches() }
    val aggressiveModeEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_AGGRESSIVE_MODE] ?: false }
    val answeredCallerTrustEnabled: Flow<Boolean> =
        dataStore.data.map { it[SpamRepository.KEY_ANSWERED_CALLER_TRUST] ?: true }
    val answeredCallerThreshold: Flow<Int> =
        dataStore.data.map {
            it[SpamRepository.KEY_ANSWERED_CALLER_THRESHOLD]
                ?: CallbackDetector.DEFAULT_ANSWERED_CALLER_THRESHOLD
        }
    val answeredCallerWindowDays: Flow<Int> =
        dataStore.data.map {
            it[SpamRepository.KEY_ANSWERED_CALLER_WINDOW_DAYS]
                ?: CallbackDetector.DEFAULT_ANSWERED_CALLER_WINDOW_DAYS
        }
    val emergencyCallbackGraceEnabled: Flow<Boolean> =
        dataStore.data.map { it[SpamRepository.KEY_EMERGENCY_CALLBACK_GRACE] ?: true }
    val emergencyCallbackWindowMinutes: Flow<Int> =
        dataStore.data.map {
            it[SpamRepository.KEY_EMERGENCY_CALLBACK_WINDOW_MINUTES]
                ?: CallbackDetector.DEFAULT_EMERGENCY_CALLBACK_WINDOW_MINUTES
        }
    val timeBlockEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_TIME_BLOCK] ?: false }
    val timeBlockStart: Flow<Int> =
        dataStore.data.map { it[SpamRepository.KEY_TIME_BLOCK_START] ?: DEFAULT_TIME_BLOCK_START }
    val timeBlockEnd: Flow<Int> =
        dataStore.data.map { it[SpamRepository.KEY_TIME_BLOCK_END] ?: DEFAULT_TIME_BLOCK_END }
    val freqEscalationEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_FREQ_ESCALATION] ?: true }
    val freqThreshold: Flow<Int> =
        dataStore.data.map { it[SpamRepository.KEY_FREQ_THRESHOLD] ?: DEFAULT_FREQUENCY_THRESHOLD }
    val onboardingDone: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_ONBOARDING_DONE] ?: false }
    internal val protectionRoleLossNoticeShown: Flow<Boolean> =
        privateDataStore.data.map { it[SpamRepository.KEY_PROTECTION_ROLE_LOSS_NOTICE_SHOWN] ?: false }
    internal val protectionRoleEverHeld: Flow<Boolean> =
        privateDataStore.data.map { it[SpamRepository.KEY_PROTECTION_ROLE_EVER_HELD] ?: false }
    internal val listenerLossNoticeShown: Flow<Boolean> =
        privateDataStore.data.map { it[SpamRepository.KEY_LISTENER_LOSS_NOTICE_SHOWN] ?: false }
    internal val listenerAccessEverGranted: Flow<Boolean> =
        privateDataStore.data.map { it[SpamRepository.KEY_LISTENER_ACCESS_EVER_GRANTED] ?: false }
    internal val lockScreenCallNoticeShown: Flow<Boolean> =
        privateDataStore.data.map { it[SpamRepository.KEY_LOCK_SCREEN_CALL_NOTICE_SHOWN] ?: false }
    val autoCleanupEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_AUTO_CLEANUP] ?: false }
    val cleanupDays: Flow<Int> = dataStore.data.map { it[SpamRepository.KEY_CLEANUP_DAYS] ?: DEFAULT_CLEANUP_DAYS }
    val mlScorerEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_ML_SCORER] ?: true }
    val rcsFilterEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_RCS_FILTER] ?: true }
    val postCallScreenEnabled: Flow<Boolean> =
        dataStore.data.map { it[SpamRepository.KEY_POST_CALL_SCREEN] ?: false }
    val notificationScreeningPackages: Flow<Set<String>> =
        dataStore.data.map { prefs ->
            NotificationScreeningSources.enabledPackages(
                prefs[SpamRepository.KEY_NOTIFICATION_SCREENING_PACKAGES],
                defaultSmsPackage(),
            )
        }
    val silentVoicemailEnabled: Flow<Boolean> =
        dataStore.data.map { it[SpamRepository.KEY_SILENT_VOICEMAIL] ?: false }
    val answerHangUpEnabled: Flow<Boolean> =
        dataStore.data.map { it[SpamRepository.KEY_ANSWER_HANG_UP] ?: false }
    val hangUpDelaySeconds: Flow<Int> =
        dataStore.data.map {
            AnswerHangUpController.clampDelaySeconds(it[SpamRepository.KEY_HANG_UP_DELAY_SECONDS])
        }
    val hardBlockStyle: Flow<HardBlockStyle> =
        dataStore.data.map { HardBlockStyle.fromStorageKey(it[SpamRepository.KEY_HARD_BLOCK_STYLE]) }
    val callTimeLimitSettings: Flow<CallTimeLimitPolicy.Settings> =
        dataStore.data.map { it.callTimeLimitSettings() }.distinctUntilChanged()
    val pushAlertEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_PUSH_ALERT] ?: true }
    val pushAlertDisabledPackages: Flow<Set<String>> =
        dataStore.data.map { it[SpamRepository.KEY_PUSH_ALERT_DISABLED] ?: emptySet() }
    val dismissedRuleConflictKeys: Flow<Set<String>> =
        dataStore.data.map { it[SpamRepository.KEY_DISMISSED_RULE_CONFLICTS] ?: emptySet() }
    internal val smsMessageCapabilityStatus: Flow<MessageCapabilityStatus> =
        dataStore.data.map { prefs ->
            MessageCapabilityStatus.decode(
                source = MessageCapabilitySource.SMS_BROADCAST,
                stateName = prefs[SpamRepository.KEY_SMS_CAPABILITY_STATE],
                apiLevel = prefs[SpamRepository.KEY_SMS_CAPABILITY_API],
                observedAtMillis = prefs[SpamRepository.KEY_SMS_CAPABILITY_OBSERVED_AT],
                latencyMillis = prefs[SpamRepository.KEY_SMS_CAPABILITY_LATENCY],
                currentApiLevel = Build.VERSION.SDK_INT,
            )
        }
    internal val notificationMessageCapabilityStatus: Flow<MessageCapabilityStatus> =
        dataStore.data.map { prefs ->
            MessageCapabilityStatus.decode(
                source = MessageCapabilitySource.NOTIFICATION_LISTENER,
                stateName = prefs[SpamRepository.KEY_NOTIFICATION_CAPABILITY_STATE],
                apiLevel = prefs[SpamRepository.KEY_NOTIFICATION_CAPABILITY_API],
                observedAtMillis = prefs[SpamRepository.KEY_NOTIFICATION_CAPABILITY_OBSERVED_AT],
                latencyMillis = prefs[SpamRepository.KEY_NOTIFICATION_CAPABILITY_LATENCY],
                currentApiLevel = Build.VERSION.SDK_INT,
            )
        }

    /** When a sync last worked, also one that found nothing new. */
    val lastSyncTimestamp: Flow<Long> = dataStore.data.map { it[SpamRepository.KEY_LAST_SYNC] ?: 0L }

    /** The day the spam data itself was made, as it says: "2026-12-19", or empty before the first download. */
    val databaseUpdated: Flow<String> = dataStore.data.map { it[SpamRepository.KEY_DB_UPDATED] ?: "" }
    val lastSyncSource: Flow<String> = dataStore.data.map { it[SpamRepository.KEY_LAST_SYNC_SOURCE] ?: "" }
    val activeProfileName: Flow<String?> = dataStore.data.map { it[SpamRepository.KEY_ACTIVE_PROFILE] }
    val appTheme: Flow<String> = dataStore.data.map { sanitizeAppTheme(it[SpamRepository.KEY_APP_THEME]) }
    val blocklistSort: Flow<BlocklistSort> = dataStore.data.map { BlocklistSort.fromStored(it[SpamRepository.KEY_BLOCKLIST_SORT]) }
    val appUpdateChecksEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_APP_UPDATE_CHECKS] ?: false }
    val strictOfflineEnabled: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_STRICT_OFFLINE] ?: false }
    val messengerCallsOff: Flow<Set<String>> = dataStore.data.map { it[SpamRepository.KEY_MESSENGER_CALLS_OFF] ?: emptySet() }
    val messengerCallDefaults: Flow<Map<String, String>> =
        dataStore.data.map { MessengerCallDefaults.decode(it[SpamRepository.KEY_MESSENGER_CALL_DEFAULTS]) }
    val twoGCallNotice: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_TWO_G_CALL_NOTICE] ?: false }
    val emergencyAlertStatus: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_EMERGENCY_ALERT_STATUS] ?: false }
    val hideCodesDuringCalls: Flow<Boolean> = dataStore.data.map { it[SpamRepository.KEY_HIDE_CODES_DURING_CALLS] ?: false }

    /** The stored release notice while [installedCode] is older and the user hasn't dismissed that release. */
    fun appReleaseNotice(installedCode: Int = BuildConfig.VERSION_CODE): Flow<AppReleaseNotice?> =
        dataStore.data
            .map { prefs ->
                val notice =
                    AppReleaseNotice(
                        versionCode = prefs[SpamRepository.KEY_RELEASE_NOTICE_CODE] ?: return@map null,
                        versionName = prefs[SpamRepository.KEY_RELEASE_NOTICE_NAME] ?: return@map null,
                        releaseUrl = prefs[SpamRepository.KEY_RELEASE_NOTICE_URL] ?: return@map null,
                        apkSha256 = prefs[SpamRepository.KEY_RELEASE_NOTICE_SHA256].orEmpty(),
                    )
                notice.takeIf { it.shouldShow(installedCode, prefs[SpamRepository.KEY_RELEASE_NOTICE_DISMISSED] ?: 0) }
            }.distinctUntilChanged()

    /**
     * Keeps [notice] unless the stored one is for a later release, so a mirror
     * serving an older signed file can't hide a newer release. Returns whether
     * it was kept.
     */
    suspend fun saveAppReleaseNotice(notice: AppReleaseNotice): Boolean {
        var kept = false
        dataStore.edit {
            if ((it[SpamRepository.KEY_RELEASE_NOTICE_CODE] ?: 0) > notice.versionCode) return@edit
            it[SpamRepository.KEY_RELEASE_NOTICE_CODE] = notice.versionCode
            it[SpamRepository.KEY_RELEASE_NOTICE_NAME] = notice.versionName
            it[SpamRepository.KEY_RELEASE_NOTICE_URL] = notice.releaseUrl
            it[SpamRepository.KEY_RELEASE_NOTICE_SHA256] = notice.apkSha256
            kept = true
        }
        return kept
    }

    suspend fun dismissAppReleaseNotice(versionCode: Int) {
        dataStore.edit { it[SpamRepository.KEY_RELEASE_NOTICE_DISMISSED] = versionCode }
    }

    /** The last list catalog a sync downloaded and checked, as published, or null before the first. */
    val storedListCatalog: Flow<String?> =
        dataStore.data.map { it[SpamRepository.KEY_LIST_CATALOG] }.distinctUntilChanged()

    suspend fun saveListCatalog(body: String) {
        dataStore.edit { it[SpamRepository.KEY_LIST_CATALOG] = body }
    }

    val appUpdateState: Flow<AppUpdateState> =
        dataStore.data.map { prefs ->
            AppUpdateState(
                status =
                    prefs[SpamRepository.KEY_APP_UPDATE_STATUS]
                        ?.let { value -> runCatching { AppUpdateStatus.valueOf(value) }.getOrNull() }
                        ?: AppUpdateStatus.NEVER_CHECKED,
                latestTag = prefs[SpamRepository.KEY_APP_UPDATE_TAG],
                releaseUrl = prefs[SpamRepository.KEY_APP_UPDATE_RELEASE_URL],
                checksumUrl = prefs[SpamRepository.KEY_APP_UPDATE_CHECKSUM_URL],
                checkedAt = prefs[SpamRepository.KEY_APP_UPDATE_CHECKED_AT] ?: 0L,
            )
        }
    val externalBlocklistSubscriptions: Flow<List<ExternalBlocklistSubscription>> =
        dataStore.data.map { prefs ->
            decodeExternalBlocklistSubscriptions(prefs[SpamRepository.KEY_EXTERNAL_BLOCKLIST_SUBSCRIPTIONS])
        }

    /**
     * Replaces the set of numbers on the last applied hot list
     * ([SpamRepository.KEY_TRENDING_NUMBERS]) and records when it was applied.
     */
    suspend fun recordTrendingNumbers(
        numbers: Set<String>,
        appliedAt: Long,
    ) = dataStore.edit { prefs ->
        if (numbers.isEmpty()) {
            prefs.remove(SpamRepository.KEY_TRENDING_NUMBERS)
        } else {
            prefs[SpamRepository.KEY_TRENDING_NUMBERS] = numbers
        }
        prefs[SpamRepository.KEY_TRENDING_APPLIED_AT] = appliedAt
    }

    /** True once a hot list has come from the network, even an empty one. */
    suspend fun hasAppliedHotList(): Boolean = dataStore.data.first()[SpamRepository.KEY_TRENDING_APPLIED_AT] != null

    suspend fun isEvidenceExpiryRuleApplied(): Boolean = dataStore.data.first()[SpamRepository.KEY_EVIDENCE_EXPIRY_RULE_APPLIED] == true

    suspend fun markEvidenceExpiryRuleApplied() {
        dataStore.edit { it[SpamRepository.KEY_EVIDENCE_EXPIRY_RULE_APPLIED] = true }
    }

    suspend fun isTrustedTextEncrypted(): Boolean = dataStore.data.first()[SpamRepository.KEY_TRUSTED_TEXT_ENCRYPTED] == true

    suspend fun markTrustedTextEncrypted() {
        dataStore.edit { it[SpamRepository.KEY_TRUSTED_TEXT_ENCRYPTED] = true }
    }

    val feedMirrorUrl: Flow<String?> = dataStore.data.map { it[SpamRepository.KEY_FEED_MIRROR_URL] }.distinctUntilChanged()

    /**
     * Saves [url] as the feed mirror in [FeedMirror]'s normal form, or clears
     * the mirror when [url] is null. Returns false, changing nothing, for an
     * address [FeedMirror] can't use.
     */
    suspend fun setFeedMirrorUrl(url: String?): Boolean {
        val normalized = url?.let(FeedMirror::normalize)
        if (url != null && normalized == null) return false
        dataStore.edit { prefs ->
            if (normalized == null) {
                prefs.remove(SpamRepository.KEY_FEED_MIRROR_URL)
            } else {
                prefs[SpamRepository.KEY_FEED_MIRROR_URL] = normalized
            }
        }
        return true
    }

    suspend fun setActiveProfileName(name: String?) =
        dataStore.edit { prefs ->
            if (name == null) {
                prefs.remove(SpamRepository.KEY_ACTIVE_PROFILE)
            } else {
                prefs[SpamRepository.KEY_ACTIVE_PROFILE] = name
            }
        }

    suspend fun replaceBlockingSettings(
        settings: BlockingProfiles.Settings,
        profileName: String?,
    ): BlockingProfiles.Snapshot {
        var previous: BlockingProfiles.Snapshot? = null
        dataStore.edit { prefs ->
            previous =
                BlockingProfiles.Snapshot(
                    settings =
                        BlockingProfiles.Settings(
                            blockCalls = prefs[SpamRepository.KEY_BLOCK_CALLS] ?: true,
                            analyzeSms = prefs[SpamRepository.KEY_BLOCK_SMS] ?: true,
                            blockHidden = prefs[SpamRepository.KEY_BLOCK_UNKNOWN] ?: false,
                            aggressive = prefs[SpamRepository.KEY_AGGRESSIVE_MODE] ?: false,
                            quietHours = prefs[SpamRepository.KEY_TIME_BLOCK] ?: false,
                            contactsOnly = prefs[SpamRepository.KEY_CONTACTS_ONLY] ?: false,
                        ),
                    activeProfileName = prefs[SpamRepository.KEY_ACTIVE_PROFILE],
                )
            prefs[SpamRepository.KEY_BLOCK_CALLS] = settings.blockCalls
            prefs[SpamRepository.KEY_BLOCK_SMS] = settings.analyzeSms
            prefs[SpamRepository.KEY_BLOCK_UNKNOWN] = settings.blockHidden
            prefs[SpamRepository.KEY_AGGRESSIVE_MODE] = settings.aggressive
            prefs[SpamRepository.KEY_TIME_BLOCK] = settings.quietHours
            prefs[SpamRepository.KEY_CONTACTS_ONLY] = settings.contactsOnly
            if (profileName == null) {
                prefs.remove(SpamRepository.KEY_ACTIVE_PROFILE)
            } else {
                prefs[SpamRepository.KEY_ACTIVE_PROFILE] = profileName
            }
        }
        return checkNotNull(previous)
    }

    // Every choice is stored, Light included: a missing key reads as the AMOLED default.
    suspend fun setAppTheme(theme: String) =
        dataStore.edit { preferences ->
            preferences[SpamRepository.KEY_APP_THEME] = sanitizeAppTheme(theme)
        }

    suspend fun setBlocklistSort(sort: BlocklistSort) =
        dataStore.edit { preferences ->
            preferences[SpamRepository.KEY_BLOCKLIST_SORT] = sort.storedValue
        }

    suspend fun setAppUpdateChecksEnabled(enabled: Boolean) =
        dataStore.edit { preferences ->
            if (enabled) {
                preferences[SpamRepository.KEY_APP_UPDATE_CHECKS] = true
            } else {
                preferences.remove(SpamRepository.KEY_APP_UPDATE_CHECKS)
            }
        }

    suspend fun recordAppUpdateState(state: AppUpdateState) =
        dataStore.edit { preferences ->
            preferences[SpamRepository.KEY_APP_UPDATE_STATUS] = state.status.name
            preferences[SpamRepository.KEY_APP_UPDATE_CHECKED_AT] = state.checkedAt
            if (state.latestTag == null) {
                preferences.remove(SpamRepository.KEY_APP_UPDATE_TAG)
            } else {
                preferences[SpamRepository.KEY_APP_UPDATE_TAG] = state.latestTag
            }
            if (state.releaseUrl == null) {
                preferences.remove(SpamRepository.KEY_APP_UPDATE_RELEASE_URL)
            } else {
                preferences[SpamRepository.KEY_APP_UPDATE_RELEASE_URL] = state.releaseUrl
            }
            if (state.checksumUrl == null) {
                preferences.remove(SpamRepository.KEY_APP_UPDATE_CHECKSUM_URL)
            } else {
                preferences[SpamRepository.KEY_APP_UPDATE_CHECKSUM_URL] = state.checksumUrl
            }
        }

    suspend fun setMlScorer(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_ML_SCORER] = enabled }

    suspend fun setRcsFilter(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_RCS_FILTER] = enabled }

    suspend fun setPostCallScreen(enabled: Boolean) =
        dataStore.edit {
            it[SpamRepository.KEY_POST_CALL_SCREEN] = enabled
        }

    suspend fun setNotificationScreeningPackage(
        packageName: String,
        enabled: Boolean,
    ) = dataStore.edit { prefs ->
        if (NotificationScreeningSources.sourceFor(packageName) == null) return@edit
        val current =
            NotificationScreeningSources.enabledPackages(
                prefs[SpamRepository.KEY_NOTIFICATION_SCREENING_PACKAGES],
                defaultSmsPackage(),
            )
        prefs[SpamRepository.KEY_NOTIFICATION_SCREENING_PACKAGES] =
            if (enabled) current + packageName else current - packageName
    }

    /** Puts the picker back to its defaults and returns the choices it held, for an Undo; null when it held none. */
    suspend fun resetNotificationScreeningPackages(): Set<String>? = clearSet(SpamRepository.KEY_NOTIFICATION_SCREENING_PACKAGES)

    /** Puts back the choices a reset took, as its Undo. */
    suspend fun restoreNotificationScreeningPackages(packageNames: Set<String>) = dataStore.edit { it[SpamRepository.KEY_NOTIFICATION_SCREENING_PACKAGES] = packageNames }

    suspend fun setNotificationScreeningPackages(packageNames: Set<String>) =
        dataStore.edit { prefs ->
            prefs[SpamRepository.KEY_NOTIFICATION_SCREENING_PACKAGES] =
                packageNames.filterTo(linkedSetOf()) { NotificationScreeningSources.sourceFor(it) != null }
        }

    suspend fun setSilentVoicemail(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_SILENT_VOICEMAIL] = enabled }

    suspend fun setAnswerHangUpEnabled(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_ANSWER_HANG_UP] = enabled }

    suspend fun setHangUpDelaySeconds(seconds: Int) =
        dataStore.edit {
            it[SpamRepository.KEY_HANG_UP_DELAY_SECONDS] = AnswerHangUpController.clampDelaySeconds(seconds)
        }

    suspend fun setHardBlockStyle(style: HardBlockStyle) = dataStore.edit { it[SpamRepository.KEY_HARD_BLOCK_STYLE] = style.storageKey }

    suspend fun setCallTimeLimitEnabled(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_CALL_TIME_LIMIT] = enabled }

    suspend fun setCallTimeLimitMinutes(minutes: Int) = dataStore.edit { it[SpamRepository.KEY_CALL_TIME_LIMIT_MINUTES] = CallTimeLimitPolicy.clampMinutes(minutes) }

    suspend fun setCallTimeLimitScope(scope: CallTimeLimitPolicy.Scope) = dataStore.edit { it[SpamRepository.KEY_CALL_TIME_LIMIT_SCOPE] = scope.storageKey }

    suspend fun setCallTimeLimitStrictUnknown(strict: Boolean) = dataStore.edit { it[SpamRepository.KEY_CALL_TIME_LIMIT_STRICT_UNKNOWN] = strict }

    suspend fun setOutgoingRingTimeout(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_OUTGOING_RING_TIMEOUT] = enabled }

    suspend fun setOutgoingRingTimeoutSeconds(seconds: Int) = dataStore.edit { it[SpamRepository.KEY_OUTGOING_RING_TIMEOUT_SECONDS] = CallTimeLimitPolicy.clampRingTimeoutSeconds(seconds) }

    /** Saves who "Call <name> instead" dials; null forgets them. */
    suspend fun setTrustedPerson(person: CallTimeLimitPolicy.TrustedPerson?) =
        dataStore.edit { preferences ->
            if (person == null) {
                preferences.remove(SpamRepository.KEY_TRUSTED_PERSON_NAME)
                preferences.remove(SpamRepository.KEY_TRUSTED_PERSON_NUMBER)
            } else {
                preferences[SpamRepository.KEY_TRUSTED_PERSON_NAME] = person.name
                preferences[SpamRepository.KEY_TRUSTED_PERSON_NUMBER] = person.number
            }
        }

    suspend fun setPushAlert(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_PUSH_ALERT] = enabled }

    internal suspend fun recordMessageCapability(status: MessageCapabilityStatus) =
        dataStore.edit { prefs ->
            val keys =
                when (status.source) {
                    MessageCapabilitySource.SMS_BROADCAST -> {
                        CapabilityPreferenceKeys(
                            state = SpamRepository.KEY_SMS_CAPABILITY_STATE,
                            api = SpamRepository.KEY_SMS_CAPABILITY_API,
                            observedAt = SpamRepository.KEY_SMS_CAPABILITY_OBSERVED_AT,
                            latency = SpamRepository.KEY_SMS_CAPABILITY_LATENCY,
                        )
                    }

                    MessageCapabilitySource.NOTIFICATION_LISTENER -> {
                        CapabilityPreferenceKeys(
                            state = SpamRepository.KEY_NOTIFICATION_CAPABILITY_STATE,
                            api = SpamRepository.KEY_NOTIFICATION_CAPABILITY_API,
                            observedAt = SpamRepository.KEY_NOTIFICATION_CAPABILITY_OBSERVED_AT,
                            latency = SpamRepository.KEY_NOTIFICATION_CAPABILITY_LATENCY,
                        )
                    }
                }
            prefs[keys.state] = status.state.name
            prefs[keys.api] = status.apiLevel.coerceIn(1, 1_000)
            prefs[keys.observedAt] = status.observedAtMillis.coerceAtLeast(0L)
            status.latencyMillis?.let { latency ->
                prefs[keys.latency] = latency.coerceAtLeast(0L)
            } ?: prefs.remove(keys.latency)
        }

    suspend fun togglePushAlertPackage(
        pkg: String,
        allowed: Boolean,
    ) = dataStore.edit { prefs ->
        val current = prefs[SpamRepository.KEY_PUSH_ALERT_DISABLED] ?: emptySet()
        val next = if (allowed) current - pkg else current + pkg
        if (next.isEmpty()) {
            prefs.remove(SpamRepository.KEY_PUSH_ALERT_DISABLED)
        } else {
            prefs[SpamRepository.KEY_PUSH_ALERT_DISABLED] = next
        }
    }

    /** Allows every app again and returns the ones that were off, for an Undo; null when none were. */
    suspend fun resetPushAlertPackages(): Set<String>? = clearSet(SpamRepository.KEY_PUSH_ALERT_DISABLED)

    /** Puts back the apps a reset turned on again, as its Undo. */
    suspend fun restorePushAlertPackages(disabled: Set<String>) = dataStore.edit { it[SpamRepository.KEY_PUSH_ALERT_DISABLED] = disabled }

    private suspend fun clearSet(key: Preferences.Key<Set<String>>): Set<String>? {
        var before: Set<String>? = null
        dataStore.edit {
            before = it[key]
            it.remove(key)
        }
        return before
    }

    suspend fun dismissRuleConflict(key: String) {
        val sanitized = key.trim().take(256)
        if (sanitized.isBlank()) return
        dataStore.edit { preferences ->
            val next = LinkedHashSet(preferences[SpamRepository.KEY_DISMISSED_RULE_CONFLICTS].orEmpty())
            next.add(sanitized)
            preferences[SpamRepository.KEY_DISMISSED_RULE_CONFLICTS] =
                next.toList().takeLast(MAX_DISMISSED_RULE_CONFLICTS).toSet()
        }
    }

    suspend fun setOnboardingDone(done: Boolean) = dataStore.edit { it[SpamRepository.KEY_ONBOARDING_DONE] = done }

    internal suspend fun setProtectionRoleLossNoticeShown(shown: Boolean) =
        privateDataStore.edit { preferences ->
            if (shown) {
                preferences[SpamRepository.KEY_PROTECTION_ROLE_LOSS_NOTICE_SHOWN] = true
            } else {
                preferences.remove(SpamRepository.KEY_PROTECTION_ROLE_LOSS_NOTICE_SHOWN)
            }
        }

    internal suspend fun setListenerLossNoticeShown(shown: Boolean) =
        privateDataStore.edit { preferences ->
            if (shown) {
                preferences[SpamRepository.KEY_LISTENER_LOSS_NOTICE_SHOWN] = true
            } else {
                preferences.remove(SpamRepository.KEY_LISTENER_LOSS_NOTICE_SHOWN)
            }
        }

    internal suspend fun setLockScreenCallNoticeShown(shown: Boolean) =
        privateDataStore.edit { preferences ->
            if (shown) {
                preferences[SpamRepository.KEY_LOCK_SCREEN_CALL_NOTICE_SHOWN] = true
            } else {
                preferences.remove(SpamRepository.KEY_LOCK_SCREEN_CALL_NOTICE_SHOWN)
            }
        }

    internal suspend fun setProtectionRoleEverHeld() = privateDataStore.edit { it[SpamRepository.KEY_PROTECTION_ROLE_EVER_HELD] = true }

    internal suspend fun setListenerAccessEverGranted() = privateDataStore.edit { it[SpamRepository.KEY_LISTENER_ACCESS_EVER_GRANTED] = true }

    val settingsPinSet: Flow<Boolean> =
        privateDataStore.data.map { it[SpamRepository.KEY_SETTINGS_PIN] != null }.distinctUntilChanged()

    /** Sets or changes the Settings PIN and clears any wrong tries. Hashing takes a moment, so it runs off the main thread. */
    suspend fun setSettingsPin(pin: String) {
        val stored = withContext(Dispatchers.Default) { SettingsPin.hash(pin) }
        privateDataStore.edit { preferences ->
            preferences[SpamRepository.KEY_SETTINGS_PIN] = stored
            preferences.remove(SpamRepository.KEY_SETTINGS_PIN_FAILURES)
            preferences.remove(SpamRepository.KEY_SETTINGS_PIN_LOCKED_UNTIL)
        }
    }

    /** Removes the Settings PIN and returns its stored hash, so Undo can put it back. */
    suspend fun removeSettingsPin(): String? {
        var removed: String? = null
        privateDataStore.edit { preferences ->
            removed = preferences[SpamRepository.KEY_SETTINGS_PIN]
            preferences.remove(SpamRepository.KEY_SETTINGS_PIN)
            preferences.remove(SpamRepository.KEY_SETTINGS_PIN_FAILURES)
            preferences.remove(SpamRepository.KEY_SETTINGS_PIN_LOCKED_UNTIL)
        }
        return removed
    }

    /** Undo for [removeSettingsPin]. */
    suspend fun restoreSettingsPin(storedHash: String) = privateDataStore.edit { it[SpamRepository.KEY_SETTINGS_PIN] = storedHash }

    /** When wrong tries have locked PIN entry until, or 0 when it's open. */
    suspend fun settingsPinLockedUntil(now: Long): Long {
        val stored = privateDataStore.data.first()[SpamRepository.KEY_SETTINGS_PIN_LOCKED_UNTIL]
        val until = SettingsPin.effectiveLockout(stored, now)
        // A lockout further off than the longest one means the clock went back. Saving the
        // capped time lets it run out an hour from now instead of moving with the clock.
        if (stored != null && stored > until && until > 0L) {
            privateDataStore.edit { it[SpamRepository.KEY_SETTINGS_PIN_LOCKED_UNTIL] = until }
        }
        return until
    }

    /** Checks [pin] against the Settings PIN, counting wrong tries and locking entry after too many. */
    suspend fun checkSettingsPin(
        pin: String,
        now: Long,
    ): SettingsPin.Check {
        val stored = privateDataStore.data.first()[SpamRepository.KEY_SETTINGS_PIN] ?: return SettingsPin.Check.Accepted
        val lockedUntil = settingsPinLockedUntil(now)
        if (lockedUntil > now) return SettingsPin.Check.LockedOut(lockedUntil)
        val right = withContext(Dispatchers.Default) { SettingsPin.matches(pin, stored) }
        var result: SettingsPin.Check = SettingsPin.Check.Accepted
        privateDataStore.edit { preferences ->
            if (right) {
                preferences.remove(SpamRepository.KEY_SETTINGS_PIN_FAILURES)
                preferences.remove(SpamRepository.KEY_SETTINGS_PIN_LOCKED_UNTIL)
            } else {
                val failures = (preferences[SpamRepository.KEY_SETTINGS_PIN_FAILURES] ?: 0) + 1
                val lockout = SettingsPin.lockoutMs(failures)
                preferences[SpamRepository.KEY_SETTINGS_PIN_FAILURES] = failures
                if (lockout > 0L) preferences[SpamRepository.KEY_SETTINGS_PIN_LOCKED_UNTIL] = now + lockout
                result = SettingsPin.Check.Wrong(if (lockout > 0L) now + lockout else 0L)
            }
        }
        return result
    }

    suspend fun setAutoCleanup(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_AUTO_CLEANUP] = enabled }

    suspend fun setCleanupDays(days: Int) = dataStore.edit { it[SpamRepository.KEY_CLEANUP_DAYS] = days }

    suspend fun setBlockCalls(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_BLOCK_CALLS] = enabled }

    suspend fun setBlockSms(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_BLOCK_SMS] = enabled }

    suspend fun setBlockUnknown(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_BLOCK_UNKNOWN] = enabled }

    suspend fun setStirShaken(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_STIR_SHAKEN] = enabled }

    suspend fun setStirTrustedAllow(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_STIR_TRUSTED_ALLOW] = enabled }

    suspend fun setContactVerifyWarning(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_CONTACT_VERIFY_WARNING] = enabled }

    suspend fun setAutoMuteLowConfidence(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_AUTOMUTE_LOW_CONFIDENCE] = enabled }

    suspend fun setNeighborSpoof(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_NEIGHBOR_SPOOF] = enabled }

    suspend fun setHeuristics(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_HEURISTICS] = enabled }

    suspend fun setSmsContent(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_SMS_CONTENT] = enabled }

    suspend fun setSmsBurst(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_SMS_BURST] = enabled }

    suspend fun setUrlStripQuery(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_URL_STRIP_QUERY] = enabled }

    suspend fun setRemoteUrlLookup(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_REMOTE_URL_LOOKUP] = enabled }

    suspend fun setLiveCallerEnrichment(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_LIVE_CALLER_ENRICHMENT] = enabled }

    suspend fun setPhoneBlockLookup(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_PHONEBLOCK_LOOKUP] = enabled }

    suspend fun setStrictOffline(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_STRICT_OFFLINE] = enabled }

    suspend fun setMessengerCallEnabled(
        packageName: String,
        enabled: Boolean,
    ) = dataStore.edit { prefs ->
        val current = prefs[SpamRepository.KEY_MESSENGER_CALLS_OFF] ?: emptySet()
        val next = if (enabled) current - packageName else current + packageName
        if (next.isEmpty()) {
            prefs.remove(SpamRepository.KEY_MESSENGER_CALLS_OFF)
        } else {
            prefs[SpamRepository.KEY_MESSENGER_CALLS_OFF] = next
        }
    }

    suspend fun setMessengerCallDefault(
        normalizedNumber: String,
        packageName: String?,
    ) = dataStore.edit { prefs ->
        val current = MessengerCallDefaults.decode(prefs[SpamRepository.KEY_MESSENGER_CALL_DEFAULTS])
        val next = MessengerCallDefaults.with(current, normalizedNumber, packageName)
        if (next.isEmpty()) {
            prefs.remove(SpamRepository.KEY_MESSENGER_CALL_DEFAULTS)
        } else {
            prefs[SpamRepository.KEY_MESSENGER_CALL_DEFAULTS] = MessengerCallDefaults.encode(next)
        }
    }

    suspend fun setTwoGCallNotice(enabled: Boolean) =
        dataStore.edit {
            it[SpamRepository.KEY_TWO_G_CALL_NOTICE] = enabled
        }

    suspend fun setEmergencyAlertStatus(enabled: Boolean) =
        dataStore.edit {
            it[SpamRepository.KEY_EMERGENCY_ALERT_STATUS] = enabled
        }

    suspend fun setHideCodesDuringCalls(enabled: Boolean) =
        dataStore.edit {
            it[SpamRepository.KEY_HIDE_CODES_DURING_CALLS] = enabled
        }

    /** The stored switch; a setting that can't be read counts as on, so a failed read never lets a request out. */
    suspend fun isStrictOffline(): Boolean =
        try {
            strictOfflineEnabled.first()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            true
        }

    suspend fun setContactWhitelist(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_CONTACT_WHITELIST] = enabled }

    suspend fun setContactsOnly(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_CONTACTS_ONLY] = enabled }

    suspend fun setSelectedContactGroups(groupKeys: Set<String>) =
        dataStore.edit { preferences ->
            val sanitized = ContactGroupCatalog.sanitizeKeys(groupKeys)
            if (sanitized.isEmpty()) {
                preferences.remove(SpamRepository.KEY_SELECTED_CONTACT_GROUPS)
            } else {
                preferences[SpamRepository.KEY_SELECTED_CONTACT_GROUPS] = sanitized
            }
        }

    suspend fun setOutgoingRiskWarning(enabled: Boolean) =
        dataStore.edit {
            it[SpamRepository.KEY_OUTGOING_RISK_WARNING] = enabled
        }

    suspend fun setOutgoingCallHold(enabled: Boolean) =
        dataStore.edit {
            it[SpamRepository.KEY_OUTGOING_CALL_HOLD] = enabled
        }

    suspend fun setRemoteControlAppWarning(enabled: Boolean) =
        dataStore.edit {
            it[SpamRepository.KEY_REMOTE_CONTROL_APP_WARNING] = enabled
        }

    suspend fun setRegionBlock(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_REGION_BLOCK] = enabled }

    suspend fun setRegulatoryPrefix(
        prefix: RegulatoryPrefix,
        enabled: Boolean,
    ) = dataStore.edit { it[prefix.key] = enabled }

    suspend fun setMeetingMode(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_MEETING_MODE] = enabled }

    suspend fun setMeetingModeCalendar(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_MEETING_MODE_CALENDAR] = enabled }

    suspend fun setSeniorCareEnabled(enabled: Boolean) = dataStore.edit { SeniorCareSettings.setEnabled(it, enabled) }

    suspend fun updateSeniorCare(change: (SeniorCareSettings) -> SeniorCareSettings) = dataStore.edit { change(SeniorCareSettings.from(it)).writeTo(it) }

    suspend fun updateLockScreenCall(change: (LockScreenCallSettings) -> LockScreenCallSettings) = dataStore.edit { change(LockScreenCallSettings.from(it)).writeTo(it) }

    suspend fun clearEndedExpectingCall(now: Long) =
        dataStore.edit {
            val until = it[SpamRepository.KEY_EXPECTING_CALL_UNTIL]
            if (until != null && until <= now) it.remove(SpamRepository.KEY_EXPECTING_CALL_UNTIL)
        }

    suspend fun setExpectingCallUntil(until: Long) =
        dataStore.edit {
            if (until > 0L) it[SpamRepository.KEY_EXPECTING_CALL_UNTIL] = until else it.remove(SpamRepository.KEY_EXPECTING_CALL_UNTIL)
        }

    suspend fun setMeetingModeApp(
        packageName: String,
        selected: Boolean,
    ) = dataStore.edit { prefs ->
        if (packageName !in MeetingModeRegistry.MEETING_APPS) return@edit
        val current = prefs[SpamRepository.KEY_MEETING_MODE_APPS].orEmpty()
        val next = if (selected) current + packageName else current - packageName
        if (next.isEmpty()) {
            prefs.remove(SpamRepository.KEY_MEETING_MODE_APPS)
        } else {
            prefs[SpamRepository.KEY_MEETING_MODE_APPS] = next
        }
    }

    suspend fun setAllowedRegions(regions: Set<String>) =
        dataStore.edit { prefs ->
            val normalized = RegionRules.normalizeRegionCodes(regions)
            if (normalized.isEmpty()) {
                prefs.remove(SpamRepository.KEY_ALLOWED_REGIONS)
                prefs[SpamRepository.KEY_REGION_BLOCK] = false
            } else {
                prefs[SpamRepository.KEY_ALLOWED_REGIONS] = normalized
            }
        }

    suspend fun setBlockInternational(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_BLOCK_INTERNATIONAL] = enabled }

    suspend fun setInternationalAllowed(countries: Set<String>) =
        dataStore.edit { prefs ->
            val normalized = InternationalCalls.normalizeAllowed(countries)
            if (normalized.isEmpty()) {
                prefs.remove(SpamRepository.KEY_INTERNATIONAL_ALLOWED)
            } else {
                prefs[SpamRepository.KEY_INTERNATIONAL_ALLOWED] = normalized
            }
        }

    suspend fun setCnapBlockPatterns(patterns: Set<String>) =
        dataStore.edit { prefs ->
            val normalized = RegionRules.normalizeNamePatterns(patterns)
            if (normalized.isEmpty()) {
                prefs.remove(SpamRepository.KEY_CNAP_BLOCK_PATTERNS)
            } else {
                prefs[SpamRepository.KEY_CNAP_BLOCK_PATTERNS] = normalized
            }
        }

    suspend fun setCategoryCallAction(
        category: CallCategory,
        action: CategoryCallAction,
    ) = dataStore.edit { preferences ->
        val updated =
            CategoryCallPolicy.update(
                serialized = preferences[SpamRepository.KEY_CATEGORY_CALL_ACTIONS].orEmpty(),
                category = category,
                action = action,
            )
        if (updated.isEmpty()) {
            preferences.remove(SpamRepository.KEY_CATEGORY_CALL_ACTIONS)
        } else {
            preferences[SpamRepository.KEY_CATEGORY_CALL_ACTIONS] = updated
        }
    }

    suspend fun setDbPrefixExpansion(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_DB_PREFIX_EXPANSION] = enabled }

    suspend fun setDbPrefixMinMatches(minimum: Int) = dataStore.edit { it[SpamRepository.KEY_DB_PREFIX_MIN_MATCHES] = minimum.coerceDbPrefixMinMatches() }

    suspend fun setAggressiveMode(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_AGGRESSIVE_MODE] = enabled }

    suspend fun setAnsweredCallerTrust(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_ANSWERED_CALLER_TRUST] = enabled }

    suspend fun setAnsweredCallerThreshold(threshold: Int) =
        dataStore.edit {
            it[SpamRepository.KEY_ANSWERED_CALLER_THRESHOLD] =
                threshold.coerceIn(
                    ANSWERED_CALLER_THRESHOLD_MIN,
                    ANSWERED_CALLER_THRESHOLD_MAX,
                )
        }

    suspend fun setAnsweredCallerWindowDays(days: Int) =
        dataStore.edit {
            it[SpamRepository.KEY_ANSWERED_CALLER_WINDOW_DAYS] =
                days.coerceIn(
                    ANSWERED_CALLER_WINDOW_DAYS_MIN,
                    ANSWERED_CALLER_WINDOW_DAYS_MAX,
                )
        }

    suspend fun setEmergencyCallbackGrace(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_EMERGENCY_CALLBACK_GRACE] = enabled }

    suspend fun setEmergencyCallbackWindowMinutes(minutes: Int) =
        dataStore.edit {
            it[SpamRepository.KEY_EMERGENCY_CALLBACK_WINDOW_MINUTES] =
                minutes.coerceIn(
                    EMERGENCY_CALLBACK_WINDOW_MINUTES_MIN,
                    EMERGENCY_CALLBACK_WINDOW_MINUTES_MAX,
                )
        }

    suspend fun setTimeBlock(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_TIME_BLOCK] = enabled }

    suspend fun setTimeBlockStart(hour: Int) = dataStore.edit { it[SpamRepository.KEY_TIME_BLOCK_START] = hour }

    suspend fun setTimeBlockEnd(hour: Int) = dataStore.edit { it[SpamRepository.KEY_TIME_BLOCK_END] = hour }

    suspend fun setFreqEscalation(enabled: Boolean) = dataStore.edit { it[SpamRepository.KEY_FREQ_ESCALATION] = enabled }

    suspend fun setFreqThreshold(threshold: Int) = dataStore.edit { it[SpamRepository.KEY_FREQ_THRESHOLD] = threshold.coerceIn(1, 25) }

    suspend fun readPrefsSnapshot(): Preferences = dataStore.data.first()

    internal suspend fun editPreferences(transform: suspend (MutablePreferences) -> Unit) {
        dataStore.edit(transform)
    }

    suspend fun readLastDataSha(): String? = dataStore.data.first()[SpamRepository.KEY_LAST_SHA]

    internal suspend fun readAcceptedSpamFeedMetadata(): AcceptedSpamFeedMetadata {
        val preferences = dataStore.data.first()
        return AcceptedSpamFeedMetadata(
            version = preferences[SpamRepository.KEY_DB_VERSION],
            updated = preferences[SpamRepository.KEY_DB_UPDATED],
            manifestDigest = preferences[SpamRepository.KEY_LAST_MANIFEST_DIGEST],
        )
    }

    suspend fun readLastDataShardHashes(): Map<String, String>? {
        val encoded = dataStore.data.first()[SpamRepository.KEY_LAST_SHARD_HASHES] ?: return null
        return runCatching { shardHashesAdapter.fromJson(encoded).orEmpty() }
            .getOrDefault(emptyMap())
    }

    suspend fun readHotDataHealth(): HotDataHealth {
        val preferences = dataStore.data.first()
        return HotDataHealth(
            lastGoodTimestamp = preferences[SpamRepository.KEY_HOT_DATA_LAST_GOOD] ?: 0L,
            unavailableFeeds = preferences[SpamRepository.KEY_HOT_DATA_UNAVAILABLE].orEmpty(),
            unreachableFeeds = preferences[SpamRepository.KEY_HOT_DATA_UNREACHABLE],
            clearedFeeds = preferences[SpamRepository.KEY_HOT_DATA_CLEARED].orEmpty(),
            refusedFeeds = preferences[SpamRepository.KEY_HOT_DATA_REFUSED].orEmpty(),
            feedGeneratedAt = decodeFeedMetadata(preferences[SpamRepository.KEY_HOT_DATA_GENERATED_AT]),
            feedDigests = decodeFeedMetadata(preferences[SpamRepository.KEY_HOT_DATA_DIGESTS]),
        )
    }

    private fun decodeFeedMetadata(encoded: String?): Map<String, String> {
        if (encoded.isNullOrBlank()) return emptyMap()
        return runCatching { shardHashesAdapter.fromJson(encoded).orEmpty() }.getOrDefault(emptyMap())
    }

    suspend fun recordHotDataHealth(
        lastGoodTimestamp: Long?,
        update: HotDataHealthUpdate,
    ) = dataStore.edit { preferences ->
        if (lastGoodTimestamp != null) {
            preferences[SpamRepository.KEY_HOT_DATA_LAST_GOOD] = lastGoodTimestamp
        }
        preferences[SpamRepository.KEY_HOT_DATA_UNAVAILABLE] = update.unavailableFeeds
        preferences[SpamRepository.KEY_HOT_DATA_UNREACHABLE] = update.unreachableFeeds
        preferences[SpamRepository.KEY_HOT_DATA_CLEARED] =
            HotDataHealthUpdate.mergeClearedFeeds(
                previous = preferences[SpamRepository.KEY_HOT_DATA_CLEARED].orEmpty(),
                resolvedFeeds = update.resolvedFeeds,
                fresh = update.clearedFeeds,
            )
        preferences[SpamRepository.KEY_HOT_DATA_REFUSED] = update.refusedFeeds
        val generatedAt =
            HotDataHealthUpdate.mergeFeedStamps(
                previous = decodeFeedMetadata(preferences[SpamRepository.KEY_HOT_DATA_GENERATED_AT]),
                fresh = update.feedGeneratedAt,
            )
        preferences[SpamRepository.KEY_HOT_DATA_GENERATED_AT] = shardHashesAdapter.toJson(generatedAt.toSortedMap())
        val digests =
            HotDataHealthUpdate.mergeFeedMetadata(
                previous = decodeFeedMetadata(preferences[SpamRepository.KEY_HOT_DATA_DIGESTS]),
                resolvedFeeds = update.resolvedFeeds,
                fresh = update.feedDigests,
            )
        preferences[SpamRepository.KEY_HOT_DATA_DIGESTS] = shardHashesAdapter.toJson(digests.toSortedMap())
    }

    /**
     * Records whether the last feed download could verify the server. A pin
     * failure is stored with its time; any later verified download clears it.
     */
    suspend fun recordFeedTrust(
        failed: Boolean,
        now: Long = System.currentTimeMillis(),
        version: Int = BuildConfig.VERSION_CODE,
    ) = dataStore.edit { preferences ->
        if (failed) {
            preferences[SpamRepository.KEY_FEED_TRUST_FAILED_AT] = now
            preferences[SpamRepository.KEY_FEED_TRUST_FAILED_VERSION] = version
        } else {
            preferences.remove(SpamRepository.KEY_FEED_TRUST_FAILED_AT)
            preferences.remove(SpamRepository.KEY_FEED_TRUST_FAILED_VERSION)
        }
    }

    /**
     * When a feed download last failed certificate verification, or 0 when the
     * last one succeeded or the failure was recorded by a different build.
     */
    suspend fun readFeedTrustFailedAt(currentVersion: Int = BuildConfig.VERSION_CODE): Long {
        val preferences = dataStore.data.first()
        return feedTrustFailureFor(
            failedAt = preferences[SpamRepository.KEY_FEED_TRUST_FAILED_AT],
            failedVersion = preferences[SpamRepository.KEY_FEED_TRUST_FAILED_VERSION],
            currentVersion = currentVersion,
        )
    }

    /** The app version that last showed the update notice for a pin failure. */
    suspend fun readFeedTrustNoticeVersion(): Int? = dataStore.data.first()[SpamRepository.KEY_FEED_TRUST_NOTICE_VERSION]

    suspend fun recordFeedTrustNoticeVersion(version: Int) =
        dataStore.edit { preferences ->
            preferences[SpamRepository.KEY_FEED_TRUST_NOTICE_VERSION] = version
        }

    /** This device's reports from the last 90 days, newest first. No-backup, like the ledger. */
    internal val communityReports: Flow<List<CommunityReportHistory.Entry>> =
        privateDataStore.data.map { CommunityReportHistory.list(it[SpamRepository.KEY_COMMUNITY_REPORT_HISTORY].orEmpty(), System.currentTimeMillis()) }

    /** Sets a report's delivery in the list behind My reports ([CommunityReportHistory.record]). */
    internal suspend fun recordCommunityReport(
        id: String,
        number: String,
        type: String,
        delivery: CommunityReportHistory.Delivery,
        now: Long,
    ) {
        privateDataStore.edit { preferences ->
            preferences[SpamRepository.KEY_COMMUNITY_REPORT_HISTORY] =
                CommunityReportHistory.record(
                    preferences[SpamRepository.KEY_COMMUNITY_REPORT_HISTORY].orEmpty(),
                    id,
                    number,
                    type,
                    delivery,
                    now,
                )
        }
    }

    /** Drops the day's claim on a report that was refused or given up on ([CommunityReportLedger.remove]). */
    suspend fun releaseCommunityReport(
        number: String,
        vote: String,
    ) {
        privateDataStore.edit { preferences ->
            preferences[SpamRepository.KEY_COMMUNITY_REPORT_LEDGER] =
                CommunityReportLedger.remove(preferences[SpamRepository.KEY_COMMUNITY_REPORT_LEDGER].orEmpty(), number, vote)
        }
    }

    /**
     * Records a community report unless the same number and vote was already
     * reported in the last day. One edit does both, so two taps that race each
     * other can't both claim it. Kept in the no-backup store: it is a day of
     * this device's activity, not a setting.
     */
    suspend fun claimCommunityReport(
        number: String,
        vote: String,
        now: Long,
    ): Boolean {
        var claimed = false
        privateDataStore.edit { preferences ->
            val live =
                CommunityReportLedger.prune(
                    preferences[SpamRepository.KEY_COMMUNITY_REPORT_LEDGER].orEmpty(),
                    now,
                )
            claimed = !CommunityReportLedger.contains(live, number, vote)
            preferences[SpamRepository.KEY_COMMUNITY_REPORT_LEDGER] =
                if (claimed) CommunityReportLedger.add(live, number, vote, now) else live
        }
        return claimed
    }

    suspend fun readExternalBlocklistSubscriptions(): List<ExternalBlocklistSubscription> =
        decodeExternalBlocklistSubscriptions(
            dataStore.data.first()[SpamRepository.KEY_EXTERNAL_BLOCKLIST_SUBSCRIPTIONS],
        )

    suspend fun saveExternalBlocklistSubscriptions(subscriptions: List<ExternalBlocklistSubscription>) =
        dataStore.edit { prefs ->
            if (subscriptions.isEmpty()) {
                prefs.remove(SpamRepository.KEY_EXTERNAL_BLOCKLIST_SUBSCRIPTIONS)
            } else {
                prefs[SpamRepository.KEY_EXTERNAL_BLOCKLIST_SUBSCRIPTIONS] =
                    externalBlocklistAdapter.toJson(subscriptions.sortedBy { it.label.lowercase() })
            }
        }

    /** A sync that reached the server and found the data here is the newest there is. */
    suspend fun recordSyncChecked() = dataStore.edit { it[SpamRepository.KEY_LAST_SYNC] = System.currentTimeMillis() }

    suspend fun recordSyncSuccess(
        sha: String?,
        syncSource: String,
        databaseVersion: Int,
        shardHashes: Map<String, String>? = null,
        databaseUpdated: String? = null,
        manifestDigest: String? = null,
    ) = dataStore.edit {
        it[SpamRepository.KEY_LAST_SYNC] = System.currentTimeMillis()
        it[SpamRepository.KEY_LAST_SYNC_SOURCE] = syncSource
        it[SpamRepository.KEY_DB_VERSION] = databaseVersion
        if (databaseUpdated != null) it[SpamRepository.KEY_DB_UPDATED] = databaseUpdated
        if (sha != null) it[SpamRepository.KEY_LAST_SHA] = sha
        if (manifestDigest != null) {
            it[SpamRepository.KEY_LAST_MANIFEST_DIGEST] = manifestDigest
        } else {
            it.remove(SpamRepository.KEY_LAST_MANIFEST_DIGEST)
        }
        if (shardHashes != null) {
            if (shardHashes.isEmpty()) {
                it.remove(SpamRepository.KEY_LAST_SHARD_HASHES)
            } else {
                it[SpamRepository.KEY_LAST_SHARD_HASHES] = shardHashes.toSortedMap().let(shardHashesAdapter::toJson)
            }
        }
    }

    /**
     * One-time cleanup of the retired optional AbstractAPI key. Earlier builds let users
     * paste a carrier-enrichment key; that entry has been removed (the app is fully free and
     * keyless), so purge any residual value from both the public and private no-backup stores.
     */
    suspend fun purgeLegacyAbstractApiKey() {
        if (privateDataStore.data.first()[SpamRepository.KEY_ABSTRACT_API_KEY] != null) {
            privateDataStore.edit { it.remove(SpamRepository.KEY_ABSTRACT_API_KEY) }
        }
        if (dataStore.data.first()[SpamRepository.KEY_ABSTRACT_API_KEY] != null) {
            dataStore.edit { it.remove(SpamRepository.KEY_ABSTRACT_API_KEY) }
        }
    }

    private fun decodeExternalBlocklistSubscriptions(raw: String?): List<ExternalBlocklistSubscription> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { externalBlocklistAdapter.fromJson(raw).orEmpty() }
            .getOrDefault(emptyList())
            // A label list imported from a file is the one kind of list without a link.
            .filter { it.id.isNotBlank() && (it.url.isNotBlank() || it.isLabelList) }
    }

    private data class CapabilityPreferenceKeys(
        val state: androidx.datastore.preferences.core.Preferences.Key<String>,
        val api: androidx.datastore.preferences.core.Preferences.Key<Int>,
        val observedAt: androidx.datastore.preferences.core.Preferences.Key<Long>,
        val latency: androidx.datastore.preferences.core.Preferences.Key<Long>,
    )
}

internal const val ANSWERED_CALLER_THRESHOLD_MIN = 1
internal const val ANSWERED_CALLER_THRESHOLD_MAX = 10
internal const val FREQ_THRESHOLD_MIN = 1
internal const val FREQ_THRESHOLD_MAX = 25
internal const val ANSWERED_CALLER_WINDOW_DAYS_MIN = 1
internal const val ANSWERED_CALLER_WINDOW_DAYS_MAX = 365
internal const val EMERGENCY_CALLBACK_WINDOW_MINUTES_MIN = 15
internal const val EMERGENCY_CALLBACK_WINDOW_MINUTES_MAX = 360

/** How many listed spam numbers must share a caller's prefix before prefix expansion blocks it. */
internal const val DB_PREFIX_MIN_MATCHES_DEFAULT = 1
internal const val DB_PREFIX_MIN_MATCHES_MIN = 1
internal const val DB_PREFIX_MIN_MATCHES_MAX = 10

internal fun Int.coerceDbPrefixMinMatches() = coerceIn(DB_PREFIX_MIN_MATCHES_MIN, DB_PREFIX_MIN_MATCHES_MAX)
