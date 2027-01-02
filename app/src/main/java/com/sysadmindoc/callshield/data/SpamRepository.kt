package com.sysadmindoc.callshield.data

import android.content.Context
import android.provider.Telephony
import androidx.annotation.VisibleForTesting
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.paging.PagingSource
import androidx.room.withTransaction
import com.sysadmindoc.callshield.data.checker.BlockResult
import com.sysadmindoc.callshield.data.checker.CheckerDependencies
import com.sysadmindoc.callshield.data.local.AppDatabase
import com.sysadmindoc.callshield.data.local.SpamDao
import com.sysadmindoc.callshield.data.model.*
import com.sysadmindoc.callshield.data.remote.ExternalBlocklistDataSource
import com.sysadmindoc.callshield.data.remote.GitHubDataSource
import com.sysadmindoc.callshield.data.remote.OkHttpExternalBlocklistDataSource
import com.sysadmindoc.callshield.data.remote.SpamDataSource
import com.sysadmindoc.callshield.data.repository.BlocklistRepository
import com.sysadmindoc.callshield.data.repository.FeedMirrorSave
import com.sysadmindoc.callshield.data.repository.SettingsRepository
import com.sysadmindoc.callshield.data.repository.SpamRepositoryImpl
import com.sysadmindoc.callshield.data.repository.SyncRepository
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import com.sysadmindoc.callshield.domain.model.BlocklistSort
import com.sysadmindoc.callshield.domain.model.CallerIdentity
import com.sysadmindoc.callshield.domain.model.LogFilter
import com.sysadmindoc.callshield.domain.model.ScreeningDiagnostics
import com.sysadmindoc.callshield.domain.model.SpamCheckResult
import com.sysadmindoc.callshield.domain.model.SyncResult
import com.sysadmindoc.callshield.util.isPhoneFormatControl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

@Suppress("TooManyFunctions", "LongParameterList")
class SpamRepository(
    context: Context,
    database: AppDatabase = AppDatabase.getInstance(context),
    remote: SpamDataSource = GitHubDataSource(),
    checkerDependencies: CheckerDependencies = CheckerDependencies(),
    settingsDataStore: DataStore<Preferences>? = null,
    privateSettingsDataStore: DataStore<Preferences>? = null,
    /** A fixed canonicalizer, for tests; null follows the phone's current region. */
    phoneIdentityCanonicalizer: PhoneIdentityCanonicalizer? = null,
    externalBlocklistDataSource: ExternalBlocklistDataSource = OkHttpExternalBlocklistDataSource(),
    wallClock: () -> Long = System::currentTimeMillis,
) {
    private val appContext: Context = context.applicationContext

    // Read through the short-lived region cache, not once per process: a SIM
    // still locked at boot reports no country, and the network's or the
    // locale's region would otherwise stand in until the app restarted.
    private val canonicalizer: () -> PhoneIdentityCanonicalizer =
        phoneIdentityCanonicalizer?.let { fixed -> { fixed } } ?: { PhoneIdentityCanonicalizer.cachedFromContext(appContext) }
    private val db: AppDatabase = database
    private val dao: SpamDao = database.spamDao()
    private val settingsRepository =
        SettingsRepository(
            dataStore = settingsDataStore ?: SettingsStores.get(appContext).settings,
            privateDataStore = privateSettingsDataStore ?: SettingsStores.get(appContext).privateSettings,
            homeRegions = { listOfNotNull(canonicalizer().homeRegionIso) + PhoneIdentityCanonicalizer.cachedOtherSimRegions(appContext) },
            defaultSmsPackage = {
                // Some OEM builds throw from the default-app lookup; no answer
                // just means only the fixed defaults apply.
                try {
                    Telephony.Sms.getDefaultSmsPackage(appContext)
                } catch (_: RuntimeException) {
                    null
                }
            },
        )
    private val spamRepositoryImpl =
        SpamRepositoryImpl(
            context = appContext,
            dao = dao,
            settingsRepository = settingsRepository,
            checkerDependencies = checkerDependencies,
            normalizePhone = { canonicalizer().canonicalizePhone(it) },
            normalizeSenderIdentity = { canonicalizer().canonicalizeIdentity(it) },
            senderRegionIso = { canonicalizer().homeRegionIso },
            otherSimRegions = { PhoneIdentityCanonicalizer.cachedOtherSimRegions(appContext) },
            equivalentForms = { canonicalizer().equivalentForms(it) },
            wallClock = wallClock,
        )
    private val syncRepository =
        SyncRepository(
            context = appContext,
            dao = dao,
            remote = remote,
            settingsRepository = settingsRepository,
            normalizeNumber = { canonicalizer().canonicalizePhone(it) },
            invalidateAllCaches = spamRepositoryImpl::invalidateAllCaches,
            runInTransaction = { block -> db.withTransaction { block() } },
            externalBlocklistDataSource = externalBlocklistDataSource,
            clock = wallClock,
            homeCallingCode = { RegionCallingCodes.forRegion(canonicalizer().homeRegionIso) },
        )
    private val blocklistRepository =
        BlocklistRepository(
            context = appContext,
            dao = dao,
            settingsRepository = settingsRepository,
            normalizeNumber = ::senderPhoneNumber,
            normalizeLogIdentity = { canonicalizer().canonicalizeIdentity(it) },
            equivalentForms = { canonicalizer().equivalentForms(it) },
            invalidateWildcardCache = spamRepositoryImpl::invalidateWildcardCache,
            invalidateKeywordCache = spamRepositoryImpl::invalidateKeywordCache,
            invalidateHashWildcardCache = spamRepositoryImpl::invalidateHashWildcardCache,
            invalidateOwnBlockCache = spamRepositoryImpl::invalidateOwnBlockCache,
            // Every block, unblock, allow and undo here runs in a transaction, so
            // the screening copy of the user's blocks is dropped once it commits.
            // Dropped earlier, a call screened mid-write could reload the old rows.
            runInTransaction = { block ->
                db.withTransaction { block() }
                spamRepositoryImpl.invalidateOwnBlockCache()
            },
        )

    companion object {
        internal val KEY_LAST_SYNC = longPreferencesKey("last_sync_timestamp")
        internal val KEY_LAST_SYNC_SOURCE = stringPreferencesKey("last_sync_source")
        internal val KEY_LAST_SHA = stringPreferencesKey("last_data_sha")
        internal val KEY_LAST_SHARD_HASHES = stringPreferencesKey("last_data_shard_hashes")
        internal val KEY_DB_VERSION = intPreferencesKey("db_version")
        internal val KEY_DB_UPDATED = stringPreferencesKey("db_updated")
        internal val KEY_LAST_MANIFEST_DIGEST = stringPreferencesKey("last_data_manifest_digest")
        internal val KEY_HOT_DATA_LAST_GOOD = longPreferencesKey("hot_data_last_good_timestamp")
        internal val KEY_HOT_DATA_UNAVAILABLE = stringSetPreferencesKey("hot_data_unavailable_feeds")
        internal val KEY_FEED_TRUST_FAILED_AT = longPreferencesKey("feed_trust_failed_at")
        internal val KEY_FEED_TRUST_FAILED_VERSION = intPreferencesKey("feed_trust_failed_version")
        internal val KEY_FEED_TRUST_NOTICE_VERSION = intPreferencesKey("feed_trust_notice_version")
        internal val KEY_HOT_DATA_UNREACHABLE = stringSetPreferencesKey("hot_data_unreachable_feeds")
        internal val KEY_HOT_DATA_CLEARED = stringSetPreferencesKey("hot_data_cleared_feeds")
        internal val KEY_HOT_DATA_REFUSED = stringSetPreferencesKey("hot_data_refused_feeds")
        internal val KEY_HOT_DATA_GENERATED_AT = stringPreferencesKey("hot_data_feed_generated_at")
        internal val KEY_HOT_DATA_DIGESTS = stringPreferencesKey("hot_data_feed_digests")
        internal val KEY_DISMISSED_RULE_CONFLICTS = stringSetPreferencesKey("dismissed_rule_conflict_keys")
        val KEY_BLOCK_CALLS = booleanPreferencesKey("block_calls_enabled")
        val KEY_BLOCK_SMS = booleanPreferencesKey("block_sms_enabled")
        val KEY_BLOCK_UNKNOWN = booleanPreferencesKey("block_unknown_enabled")
        val KEY_STIR_SHAKEN = booleanPreferencesKey("stir_shaken_enabled")

        // STIR/SHAKEN attestation-level TRUST allow. When enabled, a
        // carrier-verified PASS (attestation A/B equivalent) short-circuits
        // the weaker downstream blockers (heuristic, ML, campaign-burst,
        // frequency) — the carrier explicitly signed for this caller's
        // number so we trust it above statistical signals, but NOT above
        // explicit user blocklist entries (those still sit higher in
        // priority order). Defaulted on: the FP-fighting value is large
        // and the data is carrier-signed, not self-asserted.
        val KEY_STIR_TRUSTED_ALLOW = booleanPreferencesKey("stir_trusted_allow_enabled")

        // A notice while a contact rings whose caller ID failed the carrier's check (on by default).
        val KEY_CONTACT_VERIFY_WARNING = booleanPreferencesKey("contact_verify_warning_enabled")

        // Auto-mute mode. When enabled, blocks with confidence < 60 (weaker
        // heuristic/ML hits) are silenced via setSilenceCall() instead of
        // hard-rejected — the call reaches voicemail with no ring, and the
        // user can inspect the entry later. Off by default because the
        // current hard-reject matches most users' expectations. When
        // KEY_SILENT_VOICEMAIL is already on, that user preference wins
        // (silence-everything beats silence-only-uncertain).
        val KEY_AUTOMUTE_LOW_CONFIDENCE = booleanPreferencesKey("automute_low_confidence_enabled")
        val KEY_NEIGHBOR_SPOOF = booleanPreferencesKey("neighbor_spoof_enabled")
        val KEY_HEURISTICS = booleanPreferencesKey("heuristics_enabled")
        val KEY_SMS_CONTENT = booleanPreferencesKey("sms_content_analysis_enabled")
        val KEY_SMS_BURST = booleanPreferencesKey("sms_burst_detection_enabled")

        // Keep the old storage names so an app update preserves both settings.
        val KEY_URL_STRIP_QUERY = booleanPreferencesKey("urlhaus_strip_query_enabled")
        val KEY_REMOTE_URL_LOOKUP = booleanPreferencesKey("urlhaus_remote_lookup_enabled")
        val KEY_LIVE_CALLER_ENRICHMENT = booleanPreferencesKey("live_caller_enrichment_enabled")
        val KEY_PHONEBLOCK_LOOKUP = booleanPreferencesKey("phoneblock_lookup_enabled")
        val KEY_STRICT_OFFLINE = booleanPreferencesKey("strict_offline_enabled")

        // Messenger call buttons (#57): the catalog apps switched off (none means all on),
        // and each number's chosen app as "number=package" lines, oldest first.
        val KEY_MESSENGER_CALLS_OFF = stringSetPreferencesKey("messenger_call_buttons_off")
        val KEY_MESSENGER_CALL_DEFAULTS = stringPreferencesKey("messenger_call_defaults")

        // "Tell me when a call is on 2G" (#68): off unless turned on.
        val KEY_TWO_G_CALL_NOTICE = booleanPreferencesKey("two_g_call_notice")

        // "Emergency alert status" (#81): off unless turned on.
        val KEY_EMERGENCY_ALERT_STATUS = booleanPreferencesKey("emergency_alert_status")

        // "Hide codes during calls" (#75): off unless turned on.
        val KEY_HIDE_CODES_DURING_CALLS = booleanPreferencesKey("hide_codes_during_calls")
        val KEY_CONTACT_WHITELIST = booleanPreferencesKey("contact_whitelist_enabled")
        val KEY_CONTACTS_ONLY = booleanPreferencesKey("contacts_only_mode_enabled")
        val KEY_SELECTED_CONTACT_GROUPS = stringSetPreferencesKey("selected_contact_group_keys")
        val KEY_OUTGOING_RISK_WARNING = booleanPreferencesKey("outgoing_risk_warning_enabled")
        val KEY_OUTGOING_CALL_HOLD = booleanPreferencesKey("outgoing_call_hold_enabled")

        // "Warn about remote-control apps during calls" (#75): on unless turned off.
        val KEY_REMOTE_CONTROL_APP_WARNING = booleanPreferencesKey("remote_control_app_warning_enabled")
        val KEY_REGION_BLOCK = booleanPreferencesKey("region_block_enabled")
        val KEY_ALLOWED_REGIONS = stringSetPreferencesKey("allowed_call_regions")

        // "Block international calls": off unless turned on, with the calling codes of the countries that still ring.
        val KEY_BLOCK_INTERNATIONAL = booleanPreferencesKey("block_international_calls")
        val KEY_INTERNATIONAL_ALLOWED = stringSetPreferencesKey("international_allowed_countries")
        val KEY_CNAP_BLOCK_PATTERNS = stringSetPreferencesKey("cnap_block_patterns")

        /** The phone's own call log keeps about this much on a busy line. */
        private const val SIM_LOOK_BACK_MS = 30L * 24L * 60L * 60L * 1000L

        /** A rejected call reaches the phone's call log in a moment, a silenced one once it stops ringing. */
        internal val SIM_LOOKUP_WAITS = listOf(2_000L, 60_000L)
        val KEY_CATEGORY_CALL_ACTIONS = stringSetPreferencesKey("category_call_actions")
        val KEY_DB_PREFIX_EXPANSION = booleanPreferencesKey("db_prefix_expansion_enabled")
        val KEY_DB_PREFIX_MIN_MATCHES = intPreferencesKey("db_prefix_expansion_min_matches")
        val KEY_AGGRESSIVE_MODE = booleanPreferencesKey("aggressive_mode_enabled")
        val KEY_ANSWERED_CALLER_TRUST = booleanPreferencesKey("answered_caller_trust_enabled")
        val KEY_ANSWERED_CALLER_THRESHOLD = intPreferencesKey("answered_caller_trust_threshold")
        val KEY_ANSWERED_CALLER_WINDOW_DAYS = intPreferencesKey("answered_caller_trust_window_days")
        val KEY_EMERGENCY_CALLBACK_GRACE = booleanPreferencesKey("emergency_callback_grace_enabled")
        val KEY_EMERGENCY_CALLBACK_WINDOW_MINUTES = intPreferencesKey("emergency_callback_grace_window_minutes")

        val KEY_REG_SPAIN_400 = booleanPreferencesKey("reg_spain_400_enabled")
        val KEY_REG_INDIA_140 = booleanPreferencesKey("reg_india_140_enabled")
        val KEY_REG_BRAZIL_0303 = booleanPreferencesKey("reg_brazil_0303_enabled")
        val KEY_REG_CHILE_809 = booleanPreferencesKey("reg_chile_809_enabled")
        val KEY_REG_PERU_500 = booleanPreferencesKey("reg_peru_500_enabled")
        val KEY_REG_ITALY_0844 = booleanPreferencesKey("reg_italy_0844_enabled")
        val KEY_REG_ITALY_0843 = booleanPreferencesKey("reg_italy_0843_enabled")
        val KEY_REG_INDIA_1600_ALLOW = booleanPreferencesKey("reg_india_1600_allow_enabled")
        val KEY_REG_INDIA_1601_ALLOW = booleanPreferencesKey("reg_india_1601_allow_enabled")

        // Meeting mode: silence non-contacts while a picked meeting app holds an ongoing notification.
        val KEY_MEETING_MODE = booleanPreferencesKey("meeting_mode_enabled")
        val KEY_MEETING_MODE_APPS = stringSetPreferencesKey("meeting_mode_packages")
        val KEY_MEETING_MODE_CALENDAR = booleanPreferencesKey("meeting_mode_calendar")

        // Senior care: aids for someone who can't hear or see the phone ring (see SeniorCareSettings).
        val KEY_SENIOR_CARE = booleanPreferencesKey("senior_care_enabled")
        val KEY_SENIOR_RINGER_FLOOR = booleanPreferencesKey("senior_ringer_floor")
        val KEY_SENIOR_RINGER_FLOOR_PERCENT = intPreferencesKey("senior_ringer_floor_percent")
        val KEY_SENIOR_ESCALATING_RING = booleanPreferencesKey("senior_escalating_ring")
        val KEY_SENIOR_ESCALATE_AFTER_SECONDS = intPreferencesKey("senior_escalate_after_seconds")
        val KEY_SENIOR_MISSED_CALL_REMINDERS = booleanPreferencesKey("senior_missed_call_reminders")
        val KEY_SENIOR_REMINDER_MINUTES = intPreferencesKey("senior_reminder_minutes")
        val KEY_SENIOR_SPOKEN_REMINDER = booleanPreferencesKey("senior_spoken_reminder")
        val KEY_SENIOR_FLASH = booleanPreferencesKey("senior_flash_alerts")
        val KEY_SENIOR_SPEAK_CALLER = booleanPreferencesKey("senior_speak_caller")
        val KEY_SENIOR_STRONG_VIBRATION = booleanPreferencesKey("senior_strong_vibration")

        /** Senior care: a pulsing frame around the screen while a call rings (#53). */
        val KEY_SENIOR_PULSE_SCREEN = booleanPreferencesKey("senior_pulse_screen")

        /** Senior care: an answered call from someone known moves from the earpiece to the speaker. */
        val KEY_SENIOR_SPEAKER_ON_ANSWER = booleanPreferencesKey("senior_speaker_on_answer")

        /** Senior care: the in-call volume goes back up when it drops under a level mid-call. */
        val KEY_SENIOR_CALL_VOLUME_FLOOR = booleanPreferencesKey("senior_call_volume_floor")
        val KEY_SENIOR_CALL_VOLUME_PERCENT = intPreferencesKey("senior_call_volume_percent")

        /** Senior care: quick Block actions stay off the screens and notifications until revealed. */
        val KEY_SENIOR_HIDE_BLOCK_BUTTONS = booleanPreferencesKey("senior_hide_block_buttons")

        /** Senior care: an attention sound in turns with the spoken name, which ones, and when they change (#53). */
        val KEY_SENIOR_ATTENTION_SOUND = booleanPreferencesKey("senior_attention_sound")
        val KEY_SENIOR_ATTENTION_SOUNDS = stringSetPreferencesKey("senior_attention_sounds")

        /** The user's own attention sounds (see OwnSound); the files stay on this phone, so this isn't backed up. */
        val KEY_SENIOR_OWN_SOUNDS = stringPreferencesKey("senior_own_sounds")
        val KEY_SENIOR_ATTENTION_ROTATION = stringPreferencesKey("senior_attention_rotation")
        val KEY_SENIOR_ATTENTION_SINCE = intPreferencesKey("senior_attention_since_day")

        /** Senior care: the gap between missed-call reminders is a little different each time (#53). */
        val KEY_SENIOR_VARY_REMINDERS = booleanPreferencesKey("senior_vary_reminders")

        /** Senior care: missed calls also as a large card, and whether opening Recent calls ends their reminders (#78). */
        val KEY_SENIOR_REMINDER_CARD = booleanPreferencesKey("senior_reminder_card")
        val KEY_SENIOR_RECENTS_END_REMINDERS = booleanPreferencesKey("senior_recents_end_reminders")

        /** Senior care: the file a reminder plays in place of its chime and words (#65); it stays on this phone, so this isn't backed up. */
        val KEY_SENIOR_REMINDER_RECORDING = stringPreferencesKey("senior_reminder_recording")

        /** Senior care: the strong vibration's rhythm, by VibrationPattern.id (#53). */
        val KEY_SENIOR_VIBRATION_PATTERN = stringPreferencesKey("senior_vibration_pattern")

        /** Senior care: how many dB CallShield's own sounds are raised or lowered, and their SoundShape.id (#53). */
        val KEY_SENIOR_SOUND_GAIN_DB = intPreferencesKey("senior_sound_gain_db")
        val KEY_SENIOR_SOUND_SHAPE = stringPreferencesKey("senior_sound_shape")
        val KEY_SENIOR_SPEECH_ENGINE = stringPreferencesKey("senior_speech_engine")

        /** Senior care: a ring stays at or under a cap between two times, in minutes since midnight (#53). Blocks nothing. */
        val KEY_SENIOR_SOFTER_AT_NIGHT = booleanPreferencesKey("senior_softer_at_night")
        val KEY_SENIOR_NIGHT_START = intPreferencesKey("senior_night_start_minutes")
        val KEY_SENIOR_NIGHT_END = intPreferencesKey("senior_night_end_minutes")
        val KEY_SENIOR_NIGHT_CAP_PERCENT = intPreferencesKey("senior_night_cap_percent")
        val KEY_SENIOR_NIGHT_TRUSTED_EXEMPT = booleanPreferencesKey("senior_night_trusted_exempt")

        // "Expecting a call": unknown callers ring until this wall-clock time (0 = off).
        val KEY_EXPECTING_CALL_UNTIL = longPreferencesKey("expecting_call_until")

        // Feature 9: Time-based blocking
        val KEY_TIME_BLOCK = booleanPreferencesKey("time_block_enabled")
        val KEY_TIME_BLOCK_START = intPreferencesKey("time_block_start_hour") // 0-23
        val KEY_TIME_BLOCK_END = intPreferencesKey("time_block_end_hour")

        // Feature 10: Frequency auto-escalation
        val KEY_FREQ_ESCALATION = booleanPreferencesKey("freq_escalation_enabled")
        val KEY_FREQ_THRESHOLD = intPreferencesKey("freq_threshold")
        internal val KEY_ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        internal val KEY_PROTECTION_ROLE_LOSS_NOTICE_SHOWN =
            booleanPreferencesKey("protection_role_loss_notice_shown")
        internal val KEY_PROTECTION_ROLE_EVER_HELD =
            booleanPreferencesKey("protection_role_ever_held")
        internal val KEY_LISTENER_LOSS_NOTICE_SHOWN =
            booleanPreferencesKey("listener_loss_notice_shown")
        internal val KEY_LISTENER_ACCESS_EVER_GRANTED =
            booleanPreferencesKey("listener_access_ever_granted")
        internal val KEY_LOCK_SCREEN_CALL_NOTICE_SHOWN =
            booleanPreferencesKey("lock_screen_call_notice_shown")

        // Settings PIN (caregiver lock), in the private no-backup store only:
        // the salted hash, the wrong tries in a row and the lockout they earned.
        // See SettingsPin.
        internal val KEY_SETTINGS_PIN = stringPreferencesKey("settings_pin_hash")
        internal val KEY_SETTINGS_PIN_FAILURES = intPreferencesKey("settings_pin_failures")
        internal val KEY_SETTINGS_PIN_LOCKED_UNTIL = longPreferencesKey("settings_pin_locked_until")
        internal val KEY_AUTO_CLEANUP = booleanPreferencesKey("auto_cleanup_enabled")
        internal val KEY_CLEANUP_DAYS = intPreferencesKey("cleanup_retention_days")
        internal val KEY_ABSTRACT_API_KEY = stringPreferencesKey("abstract_api_key")
        internal val KEY_COMMUNITY_REPORT_LEDGER = stringSetPreferencesKey("community_report_ledger")
        internal val KEY_COMMUNITY_REPORT_HISTORY = stringSetPreferencesKey("community_report_history")
        internal val KEY_EXTERNAL_BLOCKLIST_SUBSCRIPTIONS =
            stringPreferencesKey("external_blocklist_subscriptions")
        val KEY_ML_SCORER = booleanPreferencesKey("ml_scorer_enabled")
        val KEY_RCS_FILTER = booleanPreferencesKey("rcs_filter_enabled")
        val KEY_POST_CALL_SCREEN = booleanPreferencesKey("post_call_screen_enabled")
        val KEY_NOTIFICATION_SCREENING_PACKAGES = stringSetPreferencesKey("notification_screening_packages")

        // Privacy-safe message-ingress health. These values contain only the
        // latest capability state, API level, and timing metadata — never a
        // sender, message body, URL, or notification package.
        internal val KEY_SMS_CAPABILITY_STATE = stringPreferencesKey("sms_capability_state")
        internal val KEY_SMS_CAPABILITY_API = intPreferencesKey("sms_capability_api")
        internal val KEY_SMS_CAPABILITY_OBSERVED_AT = longPreferencesKey("sms_capability_observed_at")
        internal val KEY_SMS_CAPABILITY_LATENCY = longPreferencesKey("sms_capability_latency")
        internal val KEY_NOTIFICATION_CAPABILITY_STATE = stringPreferencesKey("notification_capability_state")
        internal val KEY_NOTIFICATION_CAPABILITY_API = intPreferencesKey("notification_capability_api")
        internal val KEY_NOTIFICATION_CAPABILITY_OBSERVED_AT = longPreferencesKey("notification_capability_observed_at")
        internal val KEY_NOTIFICATION_CAPABILITY_LATENCY = longPreferencesKey("notification_capability_latency")

        // Silent voicemail mode: when enabled, blocked calls are silenced (no
        // ring) and routed to voicemail instead of hard-rejected. Less
        // disruptive — phone stays quiet, caller hears normal rings and
        // reaches voicemail, user can review later without the interruption
        // or the missed-call entry from a rejection.
        val KEY_SILENT_VOICEMAIL = booleanPreferencesKey("silent_voicemail_mode")
        val KEY_ANSWER_HANG_UP = booleanPreferencesKey("answer_hang_up_mode")
        val KEY_HANG_UP_DELAY_SECONDS = intPreferencesKey("hang_up_delay_seconds")

        // How a call CallShield rejects shows up afterwards: rejected, missed or quiet.
        val KEY_HARD_BLOCK_STYLE = stringPreferencesKey("hard_block_style")

        // Call time limit: hangs up a call that runs past the chosen length,
        // after a warning. See CallTimeLimitPolicy and service/CallTimeLimit.
        val KEY_CALL_TIME_LIMIT = booleanPreferencesKey("call_time_limit_enabled")
        val KEY_CALL_TIME_LIMIT_MINUTES = intPreferencesKey("call_time_limit_minutes")
        val KEY_CALL_TIME_LIMIT_SCOPE = stringPreferencesKey("call_time_limit_scope")
        val KEY_CALL_TIME_LIMIT_STRICT_UNKNOWN = booleanPreferencesKey("call_time_limit_strict_unknown")
        val KEY_TRUSTED_PERSON_NAME = stringPreferencesKey("trusted_person_name")
        val KEY_TRUSTED_PERSON_NUMBER = stringPreferencesKey("trusted_person_number")

        /** Emergency contacts on the lock screen (#80), the people one a line as "number=name". */
        val KEY_LOCK_SCREEN_CALL = booleanPreferencesKey("lock_screen_call_enabled")
        val KEY_LOCK_SCREEN_CALL_PEOPLE = stringPreferencesKey("lock_screen_call_people")

        // Hang up a call this phone places when nobody answers in time (#53).
        val KEY_OUTGOING_RING_TIMEOUT = booleanPreferencesKey("outgoing_ring_timeout_enabled")
        val KEY_OUTGOING_RING_TIMEOUT_SECONDS = intPreferencesKey("outgoing_ring_timeout_seconds")

        // A3 push-alert bridge — master toggle. When off, the registry is
        // not fed by RcsNotificationListener and PushAlertChecker returns
        // null unconditionally, so the pipeline behaves as if the feature
        // didn't exist. Default on — the bridge is the single biggest
        // false-positive fix and opt-in adoption would waste it.
        val KEY_PUSH_ALERT = booleanPreferencesKey("push_alert_enabled")

        // A3 source allowlist — opt-out semantics. The hardcoded default
        // set lives in [PushAlertRegistry.ALERT_SOURCE_PACKAGES]; this
        // StringSet records packages the user has turned OFF. An empty /
        // missing preference means "use the full default set", so future
        // additions to the default list propagate to existing users
        // without them re-enabling anything.
        val KEY_PUSH_ALERT_DISABLED = stringSetPreferencesKey("push_alert_disabled_packages")

        // Last-applied blocking profile name (BlockingProfiles.Profile.name). Persisted so the
        // Dashboard chip-row reflects the user's choice across process death / config change.
        // Without this key, _activeProfile defaulted back to null on every VM init, so the
        // Maximum profile (and every other profile) would visually "reset" — issue #2.
        val KEY_ACTIVE_PROFILE = stringPreferencesKey("active_profile_name")
        internal val KEY_APP_THEME = stringPreferencesKey("app_theme")

        /** Rules > Blocked's sort; see [com.sysadmindoc.callshield.domain.model.BlocklistSort]. */
        internal val KEY_BLOCKLIST_SORT = stringPreferencesKey("blocklist_sort")

        /** Set once [com.sysadmindoc.callshield.data.repository.KeepShownThemeOnUpgrade] has run. */
        internal val KEY_THEME_DEFAULT_SETTLED = booleanPreferencesKey("theme_default_settled")

        /** Set once stored rows carry the latest-evidence expiry; see SyncRepository.applyLatestEvidenceExpiryRule. */
        internal val KEY_EVIDENCE_EXPIRY_RULE_APPLIED = booleanPreferencesKey("evidence_expiry_rule_applied")

        /** Set once every trusted name and note is stored encrypted; see [encryptTrustedNames]. */
        internal val KEY_TRUSTED_TEXT_ENCRYPTED = booleanPreferencesKey("trusted_text_encrypted")

        /** Match sources whose description is a trusted entry's private name (see WhitelistChecker). */
        private val PRIVATE_NAME_SOURCES = setOf("manual_whitelist", "emergency_contact")
        val KEY_APP_UPDATE_CHECKS = booleanPreferencesKey("app_update_checks_enabled")

        /** The newest release the signed feed announced, and the one Home's card was last dismissed for. */
        internal val KEY_RELEASE_NOTICE_CODE = intPreferencesKey("release_notice_version_code")
        internal val KEY_RELEASE_NOTICE_NAME = stringPreferencesKey("release_notice_version_name")
        internal val KEY_RELEASE_NOTICE_URL = stringPreferencesKey("release_notice_url")
        internal val KEY_RELEASE_NOTICE_SHA256 = stringPreferencesKey("release_notice_apk_sha256")
        internal val KEY_RELEASE_NOTICE_DISMISSED = intPreferencesKey("release_notice_dismissed_code")

        /** The last signed list catalog a sync downloaded, as published. */
        internal val KEY_LIST_CATALOG = stringPreferencesKey("list_catalog_json")
        internal val KEY_APP_UPDATE_STATUS = stringPreferencesKey("app_update_status")
        internal val KEY_APP_UPDATE_TAG = stringPreferencesKey("app_update_latest_tag")
        internal val KEY_APP_UPDATE_RELEASE_URL = stringPreferencesKey("app_update_release_url")
        internal val KEY_APP_UPDATE_CHECKSUM_URL = stringPreferencesKey("app_update_checksum_url")
        internal val KEY_APP_UPDATE_CHECKED_AT = longPreferencesKey("app_update_checked_at")

        /**
         * Every number on the last applied hot list, including the ones already
         * in the database, which get no hot row of their own. The STIR/SHAKEN
         * trust allow reads it from the screening snapshot.
         */
        internal val KEY_TRENDING_NUMBERS = stringSetPreferencesKey("hot_trending_numbers")

        /**
         * When the last hot list from the network was applied, empty or not.
         * Its presence means one has been; the STIR/SHAKEN allow stops treating
         * [KEY_TRENDING_NUMBERS] as current [HOT_ROW_TTL_MS] after it.
         */
        internal val KEY_TRENDING_APPLIED_AT = longPreferencesKey("hot_trending_applied_at")

        /** How long a hot-list row, and a number's trending mark, count after the list they came on. */
        internal const val HOT_ROW_TTL_MS = 7L * 24L * 60L * 60L * 1000L

        /** Base URL of the user's feed mirror ([com.sysadmindoc.callshield.data.remote.FeedMirror]); absent means none. */
        internal val KEY_FEED_MIRROR_URL = stringPreferencesKey("feed_mirror_url")

        /** SharedPreferences key for the synchronous theme mirror (cold-start flash fix). */
        private const val KEY_THEME_CACHE = "app_theme"
        private const val KEY_POST_CALL_CACHE = "post_call_screen_enabled"

        /**
         * Static variant of [cachedAppTheme] for Activities that must resolve
         * the theme BEFORE super.onCreate (window-background selection) without
         * constructing the full repository singleton on the main thread.
         */
        fun cachedAppTheme(context: Context): String = lastShownTheme(context) ?: "amoled"

        /**
         * The theme this install last drew, or null when nothing was cached (a
         * fresh install). Every cached value is a theme that was on screen, so an
         * AMOLED cache from v1.7.29 stays AMOLED rather than turning Light as it
         * did from v1.7.37 to v1.8.1.
         */
        internal fun lastShownTheme(context: Context): String? =
            context.applicationContext
                .getSharedPreferences("theme_cache", Context.MODE_PRIVATE)
                .getString(KEY_THEME_CACHE, null)

        /** Null until the asynchronous preference has been mirrored at least once. */
        fun cachedPostCallScreenEnabled(context: Context): Boolean? {
            val cache =
                context.applicationContext
                    .getSharedPreferences("theme_cache", Context.MODE_PRIVATE)
            return if (cache.contains(KEY_POST_CALL_CACHE)) {
                cache.getBoolean(KEY_POST_CALL_CACHE, false)
            } else {
                null
            }
        }

        fun cachePostCallScreenEnabled(
            context: Context,
            enabled: Boolean,
        ) {
            context.applicationContext
                .getSharedPreferences("theme_cache", Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_POST_CALL_CACHE, enabled)
                .apply()
        }

        const val SYNC_SOURCE_REMOTE = "remote"
        const val SYNC_SOURCE_BUNDLED = "bundled"

        @Volatile
        private var instance: SpamRepository? = null

        fun getInstance(
            context: Context,
            database: AppDatabase = AppDatabase.getInstance(context),
            remote: SpamDataSource = GitHubDataSource(),
            checkerDependencies: CheckerDependencies = CheckerDependencies(),
        ): SpamRepository =
            instance ?: synchronized(this) {
                instance ?: SpamRepository(
                    context = context.applicationContext,
                    database = database,
                    remote = remote,
                    checkerDependencies = checkerDependencies,
                ).also { instance = it }
            }

        /** Whether an online check also asks PhoneBlock (#77), read once for a call that's ringing. */
        internal suspend fun readPhoneBlockLookup(context: Context): Boolean =
            SettingsStores
                .get(context)
                .settings.data
                .first()[KEY_PHONEBLOCK_LOOKUP] ?: false

        /**
         * The stored strict offline switch, read straight from the preferences file
         * without building the repository or the database. Throws when it can't be read.
         */
        internal suspend fun readStrictOffline(context: Context): Boolean =
            SettingsStores
                .get(context)
                .settings.data
                .first()[KEY_STRICT_OFFLINE] ?: false

        /** Hands [repository] to every [getInstance] caller, or forgets it when null. */
        @VisibleForTesting
        internal fun replaceInstanceForTests(repository: SpamRepository?) {
            synchronized(this) { instance = repository }
        }
    }

    // Settings
    val blockCallsEnabled: Flow<Boolean> = settingsRepository.blockCallsEnabled

    /** The numbers on the hot list applied within [HOT_ROW_TTL_MS]; empty once it's stale. */
    val trendingNumbers: Flow<Set<String>> = settingsRepository.trendingNumbers
    val blockSmsEnabled: Flow<Boolean> = settingsRepository.blockSmsEnabled
    val blockUnknownEnabled: Flow<Boolean> = settingsRepository.blockUnknownEnabled
    val stirShakenEnabled: Flow<Boolean> = settingsRepository.stirShakenEnabled
    val stirTrustedAllowEnabled: Flow<Boolean> = settingsRepository.stirTrustedAllowEnabled
    val contactVerifyWarningEnabled: Flow<Boolean> = settingsRepository.contactVerifyWarningEnabled
    val autoMuteLowConfidenceEnabled: Flow<Boolean> = settingsRepository.autoMuteLowConfidenceEnabled
    val neighborSpoofEnabled: Flow<Boolean> = settingsRepository.neighborSpoofEnabled
    val heuristicsEnabled: Flow<Boolean> = settingsRepository.heuristicsEnabled
    val smsContentEnabled: Flow<Boolean> = settingsRepository.smsContentEnabled
    val smsBurstEnabled: Flow<Boolean> = settingsRepository.smsBurstEnabled
    val urlStripQueryEnabled: Flow<Boolean> = settingsRepository.urlStripQueryEnabled
    val remoteUrlLookupEnabled: Flow<Boolean> = settingsRepository.remoteUrlLookupEnabled
    val liveCallerEnrichmentEnabled: Flow<Boolean> = settingsRepository.liveCallerEnrichmentEnabled
    val phoneBlockLookupEnabled: Flow<Boolean> = settingsRepository.phoneBlockLookupEnabled
    val contactWhitelistEnabled: Flow<Boolean> = settingsRepository.contactWhitelistEnabled
    val contactsOnlyEnabled: Flow<Boolean> = settingsRepository.contactsOnlyEnabled
    val selectedContactGroups: Flow<Set<String>> = settingsRepository.selectedContactGroups
    val outgoingRiskWarningEnabled: Flow<Boolean> = settingsRepository.outgoingRiskWarningEnabled
    val outgoingCallHoldEnabled: Flow<Boolean> = settingsRepository.outgoingCallHoldEnabled
    val remoteControlAppWarningEnabled: Flow<Boolean> = settingsRepository.remoteControlAppWarningEnabled
    val regionBlockEnabled: Flow<Boolean> = settingsRepository.regionBlockEnabled
    val enabledRegulatoryPrefixes: Flow<Set<RegulatoryPrefix>> = settingsRepository.enabledRegulatoryPrefixes
    val meetingModeEnabled: Flow<Boolean> = settingsRepository.meetingModeEnabled
    val meetingModeApps: Flow<Set<String>> = settingsRepository.meetingModeApps
    val meetingModeCalendar: Flow<Boolean> = settingsRepository.meetingModeCalendar
    val seniorCare: Flow<SeniorCareSettings> = settingsRepository.seniorCare
    val lockScreenCall: Flow<LockScreenCallSettings> = settingsRepository.lockScreenCall
    val allowedRegions: Flow<Set<String>> = settingsRepository.allowedRegions
    val blockInternationalEnabled: Flow<Boolean> = settingsRepository.blockInternationalEnabled
    val internationalAllowed: Flow<Set<String>> = settingsRepository.internationalAllowed
    val cnapBlockPatterns: Flow<Set<String>> = settingsRepository.cnapBlockPatterns
    val categoryCallActions: Flow<Map<CallCategory, CategoryCallAction>> = settingsRepository.categoryCallActions
    val dbPrefixExpansionEnabled: Flow<Boolean> = settingsRepository.dbPrefixExpansionEnabled
    val dbPrefixMinMatches: Flow<Int> = settingsRepository.dbPrefixMinMatches
    val aggressiveModeEnabled: Flow<Boolean> = settingsRepository.aggressiveModeEnabled
    val answeredCallerTrustEnabled: Flow<Boolean> = settingsRepository.answeredCallerTrustEnabled
    val answeredCallerThreshold: Flow<Int> = settingsRepository.answeredCallerThreshold
    val answeredCallerWindowDays: Flow<Int> = settingsRepository.answeredCallerWindowDays
    val emergencyCallbackGraceEnabled: Flow<Boolean> = settingsRepository.emergencyCallbackGraceEnabled
    val emergencyCallbackWindowMinutes: Flow<Int> = settingsRepository.emergencyCallbackWindowMinutes
    val timeBlockEnabled: Flow<Boolean> = settingsRepository.timeBlockEnabled
    val timeBlockStart: Flow<Int> = settingsRepository.timeBlockStart
    val timeBlockEnd: Flow<Int> = settingsRepository.timeBlockEnd
    val freqEscalationEnabled: Flow<Boolean> = settingsRepository.freqEscalationEnabled
    val freqThreshold: Flow<Int> = settingsRepository.freqThreshold
    val onboardingDone: Flow<Boolean> = settingsRepository.onboardingDone
    internal val protectionRoleLossNoticeShown: Flow<Boolean> =
        settingsRepository.protectionRoleLossNoticeShown
    internal val protectionRoleEverHeld: Flow<Boolean> =
        settingsRepository.protectionRoleEverHeld
    internal val listenerLossNoticeShown: Flow<Boolean> =
        settingsRepository.listenerLossNoticeShown
    internal val listenerAccessEverGranted: Flow<Boolean> =
        settingsRepository.listenerAccessEverGranted
    internal val lockScreenCallNoticeShown: Flow<Boolean> =
        settingsRepository.lockScreenCallNoticeShown
    val autoCleanupEnabled: Flow<Boolean> = settingsRepository.autoCleanupEnabled
    val cleanupDays: Flow<Int> = settingsRepository.cleanupDays
    val mlScorerEnabled: Flow<Boolean> = settingsRepository.mlScorerEnabled
    val rcsFilterEnabled: Flow<Boolean> = settingsRepository.rcsFilterEnabled
    val postCallScreenEnabled: Flow<Boolean> = settingsRepository.postCallScreenEnabled
    val notificationScreeningPackages: Flow<Set<String>> = settingsRepository.notificationScreeningPackages
    val silentVoicemailEnabled: Flow<Boolean> = settingsRepository.silentVoicemailEnabled
    val answerHangUpEnabled: Flow<Boolean> = settingsRepository.answerHangUpEnabled
    val hangUpDelaySeconds: Flow<Int> = settingsRepository.hangUpDelaySeconds
    val hardBlockStyle: Flow<HardBlockStyle> = settingsRepository.hardBlockStyle
    val callTimeLimitSettings: Flow<CallTimeLimitPolicy.Settings> = settingsRepository.callTimeLimitSettings
    val pushAlertEnabled: Flow<Boolean> = settingsRepository.pushAlertEnabled
    val expectingCallUntil: Flow<Long> = settingsRepository.expectingCallUntil
    val pushAlertDisabledPackages: Flow<Set<String>> = settingsRepository.pushAlertDisabledPackages
    internal val smsMessageCapabilityStatus: Flow<MessageCapabilityStatus> = settingsRepository.smsMessageCapabilityStatus
    internal val notificationMessageCapabilityStatus: Flow<MessageCapabilityStatus> =
        settingsRepository.notificationMessageCapabilityStatus
    val lastSyncTimestamp: Flow<Long> = settingsRepository.lastSyncTimestamp
    val databaseUpdated: Flow<String> = settingsRepository.databaseUpdated
    val lastSyncSource: Flow<String> = settingsRepository.lastSyncSource
    val activeProfileName: Flow<String?> = settingsRepository.activeProfileName
    val appTheme: Flow<String> = settingsRepository.appTheme
    val blocklistSort: Flow<BlocklistSort> = settingsRepository.blocklistSort
    val appUpdateChecksEnabled: Flow<Boolean> = settingsRepository.appUpdateChecksEnabled
    val strictOfflineEnabled: Flow<Boolean> = settingsRepository.strictOfflineEnabled
    val messengerCallsOff: Flow<Set<String>> = settingsRepository.messengerCallsOff
    val messengerCallDefaults: Flow<Map<String, String>> = settingsRepository.messengerCallDefaults
    val twoGCallNotice: Flow<Boolean> = settingsRepository.twoGCallNotice
    val emergencyAlertStatus: Flow<Boolean> = settingsRepository.emergencyAlertStatus
    val hideCodesDuringCalls: Flow<Boolean> = settingsRepository.hideCodesDuringCalls
    val appUpdateState: Flow<AppUpdateState> = settingsRepository.appUpdateState
    val externalBlocklistSubscriptions = settingsRepository.externalBlocklistSubscriptions
    val feedMirrorUrl: Flow<String?> = settingsRepository.feedMirrorUrl

    suspend fun setActiveProfileName(name: String?) = settingsRepository.setActiveProfileName(name)

    suspend fun replaceBlockingSettings(
        settings: BlockingProfiles.Settings,
        profileName: String?,
    ): BlockingProfiles.Snapshot = settingsRepository.replaceBlockingSettings(settings, profileName)

    suspend fun setFeedMirrorUrl(url: String?): Boolean = settingsRepository.setFeedMirrorUrl(url)

    suspend fun saveFeedMirrorUrl(url: String): FeedMirrorSave = syncRepository.saveFeedMirrorUrl(url)

    suspend fun setAppUpdateChecksEnabled(enabled: Boolean) = settingsRepository.setAppUpdateChecksEnabled(enabled)

    suspend fun setBlocklistSort(sort: BlocklistSort) = settingsRepository.setBlocklistSort(sort)

    suspend fun recordAppUpdateState(state: AppUpdateState) = settingsRepository.recordAppUpdateState(state)

    /** Persist and log only message-ingress capability metadata; never message content. */
    internal suspend fun recordMessageCapability(status: MessageCapabilityStatus) {
        try {
            settingsRepository.recordMessageCapability(status)
            android.util.Log.i("CallShieldCapability", status.privacySafeLogLine())
        } catch (exception: Exception) {
            // Capability health is advisory. A locked/corrupt settings store
            // must never prevent sender or URL screening from running.
            android.util.Log.w("CallShieldCapability", "Capability state unavailable", exception)
        }
    }

    // Synchronous mirror of the persisted theme. DataStore is async-only, so its
    // first emission arrives a frame or two after the Activity starts, flashing the
    // System-theme fallback with a synchronous cache prevents a mismatched window
    // every cold start. A tiny SharedPreferences mirror lets the ViewModel seed the
    // theme StateFlow synchronously at construction and eliminate that flash.
    private val themeCache: android.content.SharedPreferences by lazy {
        appContext.getSharedPreferences("theme_cache", Context.MODE_PRIVATE)
    }

    /** Last-known theme, read synchronously before DataStore emits. */
    fun cachedAppTheme(): String = themeCache.getString(KEY_THEME_CACHE, null) ?: "amoled"

    /** Update the synchronous theme mirror (called on writes and backfilled at start). */
    fun cacheAppTheme(theme: String) {
        themeCache
            .edit()
            .putString(KEY_THEME_CACHE, theme)
            .apply()
    }

    fun cachePostCallScreenEnabled(enabled: Boolean) {
        cachePostCallScreenEnabled(appContext, enabled)
    }

    suspend fun setAppTheme(theme: String) {
        settingsRepository.setAppTheme(theme)
        cacheAppTheme(theme)
    }

    suspend fun purgeLegacyAbstractApiKey() = settingsRepository.purgeLegacyAbstractApiKey()

    suspend fun applyLatestEvidenceExpiryRule(): Int = syncRepository.applyLatestEvidenceExpiryRule()

    /**
     * Once per install: seals the trusted names and notes saved before they
     * were kept encrypted. Marked done only when none is left plain, so a
     * Keystore that fails today gets another try at the next start.
     */
    suspend fun encryptTrustedNames() {
        if (settingsRepository.isTrustedTextEncrypted()) return
        if (blocklistRepository.sealPlainTrustedFields()) settingsRepository.markTrustedTextEncrypted()
    }

    suspend fun setMlScorer(enabled: Boolean) = settingsRepository.setMlScorer(enabled)

    suspend fun setRcsFilter(enabled: Boolean) = settingsRepository.setRcsFilter(enabled)

    suspend fun setPostCallScreen(enabled: Boolean) {
        settingsRepository.setPostCallScreen(enabled)
        cachePostCallScreenEnabled(enabled)
    }

    suspend fun setNotificationScreeningPackage(
        packageName: String,
        enabled: Boolean,
    ) = settingsRepository.setNotificationScreeningPackage(packageName, enabled)

    suspend fun resetNotificationScreeningPackages() = settingsRepository.resetNotificationScreeningPackages()

    suspend fun restoreNotificationScreeningPackages(packageNames: Set<String>) = settingsRepository.restoreNotificationScreeningPackages(packageNames)

    suspend fun setNotificationScreeningPackages(packageNames: Set<String>) {
        settingsRepository.setNotificationScreeningPackages(packageNames)
    }

    suspend fun setSilentVoicemail(enabled: Boolean) = settingsRepository.setSilentVoicemail(enabled)

    suspend fun setAnswerHangUpEnabled(enabled: Boolean) = settingsRepository.setAnswerHangUpEnabled(enabled)

    suspend fun setHangUpDelaySeconds(seconds: Int) = settingsRepository.setHangUpDelaySeconds(seconds)

    suspend fun setHardBlockStyle(style: HardBlockStyle) = settingsRepository.setHardBlockStyle(style)

    suspend fun setCallTimeLimitEnabled(enabled: Boolean) = settingsRepository.setCallTimeLimitEnabled(enabled)

    suspend fun setCallTimeLimitMinutes(minutes: Int) = settingsRepository.setCallTimeLimitMinutes(minutes)

    suspend fun setCallTimeLimitScope(scope: CallTimeLimitPolicy.Scope) = settingsRepository.setCallTimeLimitScope(scope)

    suspend fun setCallTimeLimitStrictUnknown(strict: Boolean) = settingsRepository.setCallTimeLimitStrictUnknown(strict)

    suspend fun setOutgoingRingTimeout(enabled: Boolean) = settingsRepository.setOutgoingRingTimeout(enabled)

    suspend fun setOutgoingRingTimeoutSeconds(seconds: Int) = settingsRepository.setOutgoingRingTimeoutSeconds(seconds)

    suspend fun setTrustedPerson(person: CallTimeLimitPolicy.TrustedPerson?) = settingsRepository.setTrustedPerson(person)

    suspend fun setPushAlert(enabled: Boolean) = settingsRepository.setPushAlert(enabled)

    suspend fun setExpectingCallUntil(until: Long) = settingsRepository.setExpectingCallUntil(until)

    suspend fun clearEndedExpectingCall(now: Long) = settingsRepository.clearEndedExpectingCall(now)

    /** The release Home offers, or null when this build is current or the user dismissed it. */
    val appReleaseNotice: Flow<AppReleaseNotice?> = settingsRepository.appReleaseNotice()

    suspend fun refreshAppReleaseNotice(): Boolean = syncRepository.refreshAppReleaseNotice()

    suspend fun dismissAppReleaseNotice(versionCode: Int) = settingsRepository.dismissAppReleaseNotice(versionCode)

    /** The recommended lists Settings offers to add. */
    val listCatalog: Flow<List<ListCatalogEntry>> = syncRepository.listCatalog

    suspend fun refreshListCatalog(): Boolean = syncRepository.refreshListCatalog()

    suspend fun applyCatalogListSubscription(entry: ListCatalogEntry) = syncRepository.applyCatalogListSubscription(entry)

    suspend fun togglePushAlertPackage(
        pkg: String,
        allowed: Boolean,
    ) = settingsRepository.togglePushAlertPackage(pkg, allowed)

    suspend fun resetPushAlertPackages() = settingsRepository.resetPushAlertPackages()

    suspend fun restorePushAlertPackages(disabled: Set<String>) = settingsRepository.restorePushAlertPackages(disabled)

    suspend fun setOnboardingDone(done: Boolean) = settingsRepository.setOnboardingDone(done)

    internal suspend fun setProtectionRoleLossNoticeShown(shown: Boolean) = settingsRepository.setProtectionRoleLossNoticeShown(shown)

    internal suspend fun setProtectionRoleEverHeld() = settingsRepository.setProtectionRoleEverHeld()

    internal suspend fun setListenerLossNoticeShown(shown: Boolean) = settingsRepository.setListenerLossNoticeShown(shown)

    internal suspend fun setListenerAccessEverGranted() = settingsRepository.setListenerAccessEverGranted()

    internal suspend fun setLockScreenCallNoticeShown(shown: Boolean) = settingsRepository.setLockScreenCallNoticeShown(shown)

    /** Whether a Settings PIN is set. */
    val settingsPinSet: Flow<Boolean> = settingsRepository.settingsPinSet

    suspend fun setSettingsPin(pin: String) = settingsRepository.setSettingsPin(pin)

    suspend fun removeSettingsPin(): String? = settingsRepository.removeSettingsPin()

    suspend fun restoreSettingsPin(storedHash: String) = settingsRepository.restoreSettingsPin(storedHash)

    suspend fun settingsPinLockedUntil(now: Long = System.currentTimeMillis()): Long = settingsRepository.settingsPinLockedUntil(now)

    suspend fun checkSettingsPin(
        pin: String,
        now: Long = System.currentTimeMillis(),
    ): SettingsPin.Check = settingsRepository.checkSettingsPin(pin, now)

    suspend fun setAutoCleanup(enabled: Boolean) = settingsRepository.setAutoCleanup(enabled)

    suspend fun setCleanupDays(days: Int) = settingsRepository.setCleanupDays(days)

    suspend fun setBlockCalls(enabled: Boolean) = settingsRepository.setBlockCalls(enabled)

    suspend fun setBlockSms(enabled: Boolean) = settingsRepository.setBlockSms(enabled)

    suspend fun setBlockUnknown(enabled: Boolean) = settingsRepository.setBlockUnknown(enabled)

    suspend fun setStirShaken(enabled: Boolean) = settingsRepository.setStirShaken(enabled)

    suspend fun setStirTrustedAllow(enabled: Boolean) = settingsRepository.setStirTrustedAllow(enabled)

    suspend fun setContactVerifyWarning(enabled: Boolean) = settingsRepository.setContactVerifyWarning(enabled)

    suspend fun setAutoMuteLowConfidence(enabled: Boolean) = settingsRepository.setAutoMuteLowConfidence(enabled)

    suspend fun setNeighborSpoof(enabled: Boolean) = settingsRepository.setNeighborSpoof(enabled)

    suspend fun setHeuristics(enabled: Boolean) = settingsRepository.setHeuristics(enabled)

    suspend fun setSmsContent(enabled: Boolean) = settingsRepository.setSmsContent(enabled)

    suspend fun setSmsBurst(enabled: Boolean) = settingsRepository.setSmsBurst(enabled)

    suspend fun setUrlStripQuery(enabled: Boolean) = settingsRepository.setUrlStripQuery(enabled)

    suspend fun setRemoteUrlLookup(enabled: Boolean) = settingsRepository.setRemoteUrlLookup(enabled)

    suspend fun setLiveCallerEnrichment(enabled: Boolean) = settingsRepository.setLiveCallerEnrichment(enabled)

    suspend fun setPhoneBlockLookup(enabled: Boolean) = settingsRepository.setPhoneBlockLookup(enabled)

    suspend fun setStrictOffline(enabled: Boolean) = settingsRepository.setStrictOffline(enabled)

    suspend fun isStrictOffline(): Boolean = settingsRepository.isStrictOffline()

    suspend fun setMessengerCallEnabled(
        packageName: String,
        enabled: Boolean,
    ) = settingsRepository.setMessengerCallEnabled(packageName, enabled)

    /** [number]'s messenger, or back to the phone when [packageName] is null. */
    suspend fun setMessengerCallDefault(
        number: String,
        packageName: String?,
    ) = settingsRepository.setMessengerCallDefault(normalizeNumber(number), packageName)

    suspend fun setTwoGCallNotice(enabled: Boolean) = settingsRepository.setTwoGCallNotice(enabled)

    suspend fun setEmergencyAlertStatus(enabled: Boolean) = settingsRepository.setEmergencyAlertStatus(enabled)

    suspend fun setHideCodesDuringCalls(enabled: Boolean) = settingsRepository.setHideCodesDuringCalls(enabled)

    suspend fun setContactWhitelist(enabled: Boolean) = settingsRepository.setContactWhitelist(enabled)

    suspend fun setContactsOnly(enabled: Boolean) = settingsRepository.setContactsOnly(enabled)

    suspend fun setSelectedContactGroups(groupKeys: Set<String>) = settingsRepository.setSelectedContactGroups(groupKeys)

    suspend fun setOutgoingRiskWarning(enabled: Boolean) = settingsRepository.setOutgoingRiskWarning(enabled)

    suspend fun setOutgoingCallHold(enabled: Boolean) = settingsRepository.setOutgoingCallHold(enabled)

    suspend fun setRemoteControlAppWarning(enabled: Boolean) = settingsRepository.setRemoteControlAppWarning(enabled)

    suspend fun setRegionBlock(enabled: Boolean) = settingsRepository.setRegionBlock(enabled)

    suspend fun setRegulatoryPrefix(
        prefix: RegulatoryPrefix,
        enabled: Boolean,
    ) = settingsRepository.setRegulatoryPrefix(prefix, enabled)

    suspend fun setMeetingMode(enabled: Boolean) = settingsRepository.setMeetingMode(enabled)

    suspend fun setMeetingModeCalendar(enabled: Boolean) = settingsRepository.setMeetingModeCalendar(enabled)

    suspend fun setSeniorCareEnabled(enabled: Boolean) = settingsRepository.setSeniorCareEnabled(enabled)

    suspend fun updateSeniorCare(change: (SeniorCareSettings) -> SeniorCareSettings) = settingsRepository.updateSeniorCare(change)

    suspend fun updateLockScreenCall(change: (LockScreenCallSettings) -> LockScreenCallSettings) = settingsRepository.updateLockScreenCall(change)

    suspend fun setMeetingModeApp(
        packageName: String,
        selected: Boolean,
    ) = settingsRepository.setMeetingModeApp(packageName, selected)

    suspend fun setAllowedRegions(regions: Set<String>) = settingsRepository.setAllowedRegions(regions)

    suspend fun setBlockInternational(enabled: Boolean) = settingsRepository.setBlockInternational(enabled)

    suspend fun setInternationalAllowed(countries: Set<String>) = settingsRepository.setInternationalAllowed(countries)

    suspend fun setCnapBlockPatterns(patterns: Set<String>) = settingsRepository.setCnapBlockPatterns(patterns)

    suspend fun setCategoryCallAction(
        category: CallCategory,
        action: CategoryCallAction,
    ) = settingsRepository.setCategoryCallAction(category, action)

    suspend fun setDbPrefixExpansion(enabled: Boolean) = settingsRepository.setDbPrefixExpansion(enabled)

    suspend fun setDbPrefixMinMatches(minimum: Int) = settingsRepository.setDbPrefixMinMatches(minimum)

    suspend fun setAggressiveMode(enabled: Boolean) = settingsRepository.setAggressiveMode(enabled)

    suspend fun setAnsweredCallerTrust(enabled: Boolean) = settingsRepository.setAnsweredCallerTrust(enabled)

    suspend fun setAnsweredCallerThreshold(threshold: Int) = settingsRepository.setAnsweredCallerThreshold(threshold)

    suspend fun setAnsweredCallerWindowDays(days: Int) = settingsRepository.setAnsweredCallerWindowDays(days)

    suspend fun setEmergencyCallbackGrace(enabled: Boolean) = settingsRepository.setEmergencyCallbackGrace(enabled)

    suspend fun setEmergencyCallbackWindowMinutes(minutes: Int) = settingsRepository.setEmergencyCallbackWindowMinutes(minutes)

    suspend fun setTimeBlock(enabled: Boolean) = settingsRepository.setTimeBlock(enabled)

    suspend fun setTimeBlockStart(hour: Int) = settingsRepository.setTimeBlockStart(hour)

    suspend fun setTimeBlockEnd(hour: Int) = settingsRepository.setTimeBlockEnd(hour)

    suspend fun setFreqEscalation(enabled: Boolean) = settingsRepository.setFreqEscalation(enabled)

    suspend fun setFreqThreshold(threshold: Int) = settingsRepository.setFreqThreshold(threshold)

    /**
     * Read the full preferences snapshot once. Use this from hot paths
     * (CallScreeningService, SmsReceiver) that need several settings at
     * once — calling [Flow.first] per key regresses the 5-second deadline.
     */
    suspend fun readPrefsSnapshot(): Preferences = settingsRepository.readPrefsSnapshot()

    internal suspend fun findExactSpamNumber(normalized: String) = spamRepositoryImpl.findByNumberInternal(normalized)

    /** Forms of a normalized number to match stored rows against, as the screening pipeline does. */
    internal fun lookupForms(normalized: String): List<String> = canonicalizer().equivalentForms(normalized)

    /** When [normalized] last appeared in a text CallShield flagged, within the last 30 days, or null. */
    internal suspend fun lastFlaggedTextSighting(
        normalized: String,
        now: Long = System.currentTimeMillis(),
    ): Long? = blocklistRepository.lastFlaggedTextSighting(lookupForms(normalized), now)

    /** CallShield's latest block of a call or text from [normalized] in the last 30 days, for the outgoing-call hold, or null. */
    internal suspend fun lastBlockFrom(
        normalized: String,
        now: Long = System.currentTimeMillis(),
    ): BlockedCall? = blocklistRepository.lastBlockFrom(lookupForms(normalized), now)

    /** CallShield's blocks since [since], without the meeting and schedule silences that say nothing about the caller. */
    internal suspend fun recentSpamBlocks(since: Long): List<BlockedCall> = spamRepositoryImpl.getRecentBlockedNumbersInternal(since)

    internal suspend fun warmScreeningCaches() = spamRepositoryImpl.warmScreeningCaches()

    internal fun hasWarmScreeningCachesForTests(): Boolean = spamRepositoryImpl.hasWarmScreeningCachesForTests()

    internal suspend fun hasActiveWhitelistEntry(normalized: String): Boolean = activeWhitelistEntry(normalized) != null

    /** The allow-list entry that lets [normalized] through now, with the description the user gave it, or null. */
    internal suspend fun activeWhitelistEntry(normalized: String): WhitelistEntry? =
        spamRepositoryImpl.findWhitelistEntryInternal(normalized)
            ?: spamRepositoryImpl.findWhitelistRangeEntryInternal(lookupForms(normalized))
            ?: spamRepositoryImpl.findTemporaryWhitelistEntryInternal(normalized)

    internal suspend fun editPreferences(transform: suspend (MutablePreferences) -> Unit) {
        settingsRepository.editPreferences(transform)
    }

    // ── Primary spam check ─────────────────────────────────────────────

    /**
     * @param realtimeCall `true` for live incoming calls/SMS (the default) —
     *   feeds `CampaignDetector` and may surface the suspicious-caller overlay.
     *   Pass `false` from the historical call-log / SMS-inbox scanners so they
     *   don't poison the bounded local campaign detector with old numbers (any
     *   5+ historical unknowns sharing an NPA-NXX would otherwise flag that
     *   prefix as an active campaign for the next hour) and don't pop overlays for
     *   calls that already happened.
     * @param prefsSnapshot caller-supplied prefs read. Pass a pre-loaded
     *   snapshot to avoid repeating the DataStore read when the caller has
     *   already taken one (e.g. CallShieldScreeningService).
     *   A trusted number's result carries its private name in the description:
     *   sealed for a live call, which never waits on the Keystore, and opened
     *   otherwise, for Lookup and the number's screen to show.
     */
    suspend fun isSpam(
        number: String,
        smsBody: String? = null,
        realtimeCall: Boolean = true,
        prefsSnapshot: Preferences? = null,
        callerIdentity: CallerIdentity? = null,
    ): SpamCheckResult {
        val result =
            spamRepositoryImpl.isSpam(
                number = number,
                smsBody = smsBody,
                realtimeCall = realtimeCall,
                prefsSnapshot = prefsSnapshot,
                callerIdentity = callerIdentity,
            )
        if (realtimeCall || result.matchSource !in PRIVATE_NAME_SOURCES) return result
        return result.copy(description = PrivateText.open(result.description))
    }

    // ── SMS-specific check ─────────────────────────────────────────────

    /**
     * @param realtimeCall see [isSpam] — pass `false` from historical scanners.
     * @param subscriptionId the SIM subscription a live text arrived on, when known.
     */
    suspend fun isSpamSms(
        number: String,
        body: String,
        realtimeCall: Boolean = true,
        prefsSnapshot: Preferences? = null,
        fromSmsInbox: Boolean = true,
        subscriptionId: Int? = null,
    ): SpamCheckResult =
        spamRepositoryImpl.isSpamSms(
            number = number,
            body = body,
            realtimeCall = realtimeCall,
            prefsSnapshot = prefsSnapshot,
            fromSmsInbox = fromSmsInbox,
            subscriptionId = subscriptionId,
        )

    /**
     * Whether the user blocked [number] themselves, in any spelling, and the
     * block is still on. Answered from memory once loaded, so the screening
     * service can ask before letting a saved contact ring.
     */
    suspend fun hasOwnBlock(number: String): Boolean {
        val normalized = canonicalizer().canonicalizePhone(number)
        if (normalized.isBlank()) return false
        return spamRepositoryImpl.hasOwnBlockCachedInternal(canonicalizer().equivalentForms(normalized))
    }

    /**
     * The user's keyword rules alone, for a message whose sender can't be
     * screened as a number: a short code, a business or a contact's name.
     * Null when no rule matches.
     */
    suspend fun checkKeywordRules(body: String): SpamCheckResult? =
        spamRepositoryImpl.firstKeywordRuleMatch(body)?.let { rule ->
            BlockResult
                .block(
                    matchSource = "keyword",
                    type = "sms_spam",
                    description = appContext.getString(com.sysadmindoc.callshield.R.string.block_reason_keyword, rule.keyword),
                    ruleId = rule.id,
                ).toSpamCheckResult()
        }

    // ── Pipeline trace (diagnostic) ─────────────────────────────────────
    suspend fun traceRules(number: String): com.sysadmindoc.callshield.data.checker.PipelineTrace = spamRepositoryImpl.traceRules(number)

    /** The name of every checker in the call chain and the SMS extensions. */
    internal val checkerNames: List<String> get() = spamRepositoryImpl.checkerNames

    // ── Sync ───────────────────────────────────────────────────────────

    /**
     * @param force When true, skips the SHA check and always downloads.
     *              Used for manual sync to guarantee fresh data.
     */
    suspend fun syncFromGitHub(force: Boolean = false): SyncResult = syncRepository.syncFromGitHub(force)

    suspend fun previewExternalBlocklistSubscription(
        url: String,
        label: String = "",
        kind: String = ExternalBlocklistSubscription.KIND_BLOCKLIST,
    ) = syncRepository.previewExternalBlocklistSubscription(url, label, kind)

    suspend fun applyExternalBlocklistSubscription(
        url: String,
        label: String = "",
        kind: String = ExternalBlocklistSubscription.KIND_BLOCKLIST,
    ) = syncRepository.applyExternalBlocklistSubscription(url, label, kind)

    /** Adds the caller label list in a picked file; see [SyncRepository.importCallerLabelFile]. */
    suspend fun importCallerLabelFile(
        fileName: String,
        bytes: ByteArray,
    ) = syncRepository.importCallerLabelFile(fileName, bytes)

    /** The same, for a picked file already copied to [file]; a YACB database is read from it as a stream. */
    suspend fun importCallerLabelFile(
        fileName: String,
        file: java.io.File,
    ) = syncRepository.importCallerLabelFile(fileName, file)

    /** Puts a file label list's labels back from a backup; the caller holds the sync lock. */
    internal suspend fun restoreFileLabelList(
        subscription: ExternalBlocklistSubscription,
        labels: List<CallerLabel>,
    ) = syncRepository.restoreFileLabelList(subscription, labels)

    /**
     * What an imported caller label list says about [number], from the first
     * list in the settings order that labels it, or null when none does. It's
     * someone else's description, so it's shown as a label from that list and
     * never as the caller's name.
     */
    suspend fun callerLabelFor(number: String): CallerLabelMatch? {
        val normalized = normalizeNumber(number)
        if (normalized.isBlank()) return null
        val labels = dao.findCallerLabels(lookupForms(normalized))
        if (labels.isEmpty()) return null
        return settingsRepository
            .readExternalBlocklistSubscriptions()
            .filter { it.enabled && it.isLabelList }
            .firstNotNullOfOrNull { list ->
                labels
                    .firstOrNull { it.source == list.source }
                    ?.let { CallerLabelMatch(label = it.label, category = it.category, listName = list.label) }
            }
    }

    suspend fun setExternalBlocklistSubscriptionEnabled(
        id: String,
        enabled: Boolean,
    ) = syncRepository.setExternalBlocklistSubscriptionEnabled(id, enabled)

    suspend fun setExternalBlocklistMinReports(
        id: String,
        minReports: Int,
    ) = syncRepository.setExternalBlocklistMinReports(id, minReports)

    suspend fun removeExternalBlocklistSubscription(id: String) = syncRepository.removeExternalBlocklistSubscription(id)

    suspend fun undoRemoveExternalBlocklistSubscription(id: String) = syncRepository.undoRemoveExternalBlocklistSubscription(id)

    suspend fun refreshDueExternalBlocklists(now: Long = System.currentTimeMillis()): List<ExternalBlocklistRefreshOutcome> = syncRepository.refreshDueExternalBlocklists(now)

    /** Runs [block] with no sync or list refresh, removal or toggle in between; see [SyncRepository.holdingSyncLock]. */
    internal suspend fun <T> holdingSyncLock(block: suspend () -> T): T = syncRepository.holdingSyncLock(block)

    /** False when this number and vote type was already reported in the last day. */
    suspend fun claimCommunityReport(
        number: String,
        vote: String,
        now: Long = System.currentTimeMillis(),
    ): Boolean = settingsRepository.claimCommunityReport(number, vote, now)

    /** The database version and date the app last accepted, for a false-alarm report. */
    internal suspend fun readAcceptedSpamFeedMetadata() = settingsRepository.readAcceptedSpamFeedMetadata()

    suspend fun releaseCommunityReport(
        number: String,
        vote: String,
    ) = settingsRepository.releaseCommunityReport(number, vote)

    /** This device's reports from the last 90 days, newest first ([CommunityReportHistory]). */
    internal val communityReports: Flow<List<CommunityReportHistory.Entry>> = settingsRepository.communityReports

    internal suspend fun recordCommunityReport(
        report: CommunityReport,
        delivery: CommunityReportHistory.Delivery,
    ) = settingsRepository.recordCommunityReport(report.id, report.number, report.type, delivery, System.currentTimeMillis())

    // ── Blocklist management ───────────────────────────────────────────
    suspend fun blockNumber(
        number: String,
        type: String = "unknown",
        description: String = "",
        cleanupExpired: Boolean = true,
        keepLocal: Boolean = false,
        blockedAt: Long? = null,
    ) = blocklistRepository.blockNumber(number, type, description, cleanupExpired = cleanupExpired, keepLocal = keepLocal, blockedAt = blockedAt)

    /**
     * Whether blocking [numbers] has to ask for the Settings PIN first: one is
     * set, and the block would delete a trusted caller's question, photo or
     * ring sound (#53, #60). A file import skips trusted numbers, so it never does.
     */
    suspend fun blockNeedsPin(numbers: Collection<String>): Boolean = settingsPinSet.first() && blocklistRepository.blockRemovesGuardedEntry(numbers)

    internal suspend fun blockNumbersChunk(entries: List<LocalBlocklistEntry>): BlocklistRepository.ChunkResult = blocklistRepository.blockNumbersChunk(entries)

    suspend fun temporaryBlockNumber(
        number: String,
        expiresAt: Long,
        type: String = "unknown",
        description: String = "",
        keepLocal: Boolean = false,
        blockedAt: Long? = null,
    ) = blocklistRepository.temporaryBlockNumber(number, expiresAt, type, description, keepLocal, blockedAt)

    suspend fun cleanupExpiredTemporaryDecisions() = blocklistRepository.cleanupExpiredTemporaryDecisions()

    suspend fun temporaryAllowNumber(
        number: String,
        expiresAt: Long,
        description: String = "",
    ) = blocklistRepository.temporaryAllowNumber(number, expiresAt, description)

    suspend fun unblockNumber(number: SpamNumber) = blocklistRepository.unblockNumber(number)

    suspend fun restoreBlockedNumber(number: SpamNumber) = blocklistRepository.restoreBlockedNumber(number)

    suspend fun unblockByNumber(number: String) = blocklistRepository.unblockByNumber(number)

    suspend fun blockNumberUndoable(
        number: String,
        type: String,
        description: String,
    ) = blocklistRepository.blockNumberUndoable(number, type, description)

    suspend fun undoBlock(undo: BlocklistRepository.BlockUndo) = blocklistRepository.undoBlock(undo)

    suspend fun temporaryDecisionUndoable(
        number: String,
        allow: Boolean,
        expiresAt: Long,
        type: String = "unknown",
        description: String = "",
    ) = blocklistRepository.temporaryDecisionUndoable(number, allow, expiresAt, type, description)

    /** See [BlocklistRepository.trustUndoable]. */
    suspend fun trustUndoable(
        number: String,
        description: String,
    ) = blocklistRepository.trustUndoable(number, description)

    suspend fun restoreDecision(snapshot: BlocklistRepository.DecisionSnapshot) = blocklistRepository.restoreDecision(snapshot)

    suspend fun addWildcardRuleUndoable(
        pattern: String,
        isRegex: Boolean = false,
        description: String = "",
    ) = blocklistRepository.addWildcardRuleUndoable(pattern, isRegex, description)

    suspend fun undoWildcardRule(undo: BlocklistRepository.WildcardUndo) = blocklistRepository.undoWildcardRule(undo)

    // Undo for a deleted rule or trusted number: the deleted row goes back as it was.
    suspend fun restoreWildcardRule(rule: WildcardRule) = blocklistRepository.restoreWildcardRule(rule)

    suspend fun restoreHashWildcardRule(rule: HashWildcardRule) = blocklistRepository.restoreHashWildcardRule(rule)

    suspend fun restoreKeywordRule(rule: SmsKeywordRule) = blocklistRepository.restoreKeywordRule(rule)

    suspend fun restoreWhitelistEntry(entry: WhitelistEntry) = blocklistRepository.restoreWhitelistEntry(entry)

    // ── Numbers that never call the user ───────────────────────────────
    fun observeInboundOnlyNumbers(): Flow<List<InboundOnlyNumber>> = blocklistRepository.observeInboundOnlyNumbers()

    suspend fun getInboundOnlyNumbers(): List<InboundOnlyNumber> = blocklistRepository.getInboundOnlyNumbers()

    suspend fun findInboundOnly(number: String): InboundOnlyNumber? = blocklistRepository.findInboundOnly(number)

    suspend fun markInboundOnly(
        number: String,
        description: String = "",
        addedAt: Long = System.currentTimeMillis(),
    ): InboundOnlyNumber? = blocklistRepository.markInboundOnly(number, description, addedAt)

    suspend fun unmarkInboundOnly(number: String): InboundOnlyNumber? = blocklistRepository.unmarkInboundOnly(number)

    suspend fun restoreInboundOnly(entry: InboundOnlyNumber) = blocklistRepository.restoreInboundOnly(entry)

    // ── Wildcard rules (Feature 8) ─────────────────────────────────────
    fun getAllWildcardRules(): Flow<List<WildcardRule>> = blocklistRepository.getAllWildcardRules()

    suspend fun addWildcardRule(
        pattern: String,
        isRegex: Boolean = false,
        description: String = "",
        schedule: TimeSchedule = TimeSchedule(),
        expiresAt: Long? = null,
    ) = blocklistRepository.addWildcardRule(pattern, isRegex, description, schedule, expiresAt)

    suspend fun deleteWildcardRule(rule: WildcardRule) = blocklistRepository.deleteWildcardRule(rule)

    suspend fun toggleWildcardRule(
        id: Long,
        enabled: Boolean,
    ) = blocklistRepository.toggleWildcardRule(id, enabled)

    suspend fun renewWildcardRule(
        id: Long,
        expiresAt: Long?,
    ) = blocklistRepository.renewWildcardRule(id, expiresAt)

    // ── Hash wildcard rules (A5, length-locked `#` patterns) ───────────
    fun getAllHashWildcardRules(): Flow<List<HashWildcardRule>> = blocklistRepository.getAllHashWildcardRules()

    fun observeAllPrefixes(): Flow<List<SpamPrefix>> = blocklistRepository.observeAllPrefixes()

    suspend fun addHashWildcardRule(
        pattern: String,
        description: String = "",
        schedule: TimeSchedule = TimeSchedule(),
        expiresAt: Long? = null,
    ): Boolean = blocklistRepository.addHashWildcardRule(pattern, description, schedule, expiresAt)

    suspend fun deleteHashWildcardRule(rule: HashWildcardRule) = blocklistRepository.deleteHashWildcardRule(rule)

    suspend fun toggleHashWildcardRule(
        id: Long,
        enabled: Boolean,
    ) = blocklistRepository.toggleHashWildcardRule(id, enabled)

    suspend fun renewHashWildcardRule(
        id: Long,
        expiresAt: Long?,
    ) = blocklistRepository.renewHashWildcardRule(id, expiresAt)

    // ── Call log ───────────────────────────────────────────────────────
    @Suppress("LongParameterList")
    suspend fun logBlockedCall(
        number: String,
        isCall: Boolean = true,
        smsBody: String? = null,
        matchReason: String = "",
        confidence: Int = 100,
        timestamp: Long = System.currentTimeMillis(),
        logKey: String? = null,
        ruleId: Long? = null,
        pipelineDiagnostic: String? = null,
        origid: String? = null,
        simLabel: String? = null,
    ) = blocklistRepository.logBlockedCall(
        number = number,
        isCall = isCall,
        smsBody = smsBody,
        matchReason = matchReason,
        confidence = confidence,
        timestamp = timestamp,
        logKey = logKey,
        ruleId = ruleId,
        pipelineDiagnostic = pipelineDiagnostic,
        origid = origid,
        simLabel = simLabel,
    )

    /** Keeps the numbers [smsBody] asks the reader to call, for a flagged text that gets no log row. */
    suspend fun rememberCallbackNumbers(
        sender: String,
        smsBody: String?,
    ) = blocklistRepository.rememberCallbackNumbers(sender, smsBody)

    /** Stops holding calls over [normalized]'s flagged texts, or over it as a callback number. */
    suspend fun forgetFlaggedTextNumbers(normalized: String) = blocklistRepository.forgetFlaggedTextNumbers(normalized, lookupForms(normalized))

    /** Logs a flagged text once, however many screening paths saw it ([BlocklistRepository.logFlaggedText]). */
    suspend fun logFlaggedText(
        number: String,
        smsBody: String?,
        matchReason: String,
        confidence: Int,
        ruleId: Long? = null,
        pipelineDiagnostic: String? = null,
        timestamp: Long = System.currentTimeMillis(),
    ): Boolean = blocklistRepository.logFlaggedText(number, smsBody, matchReason, confidence, ruleId, pipelineDiagnostic, timestamp)

    @Suppress("LongParameterList")
    suspend fun logScreeningExemption(
        number: String,
        isCall: Boolean = false,
        smsBody: String? = null,
        matchReason: String,
        type: String = "safety_floor",
        confidence: Int = 100,
        timestamp: Long = System.currentTimeMillis(),
        ruleId: Long? = null,
        pipelineDiagnostic: String? = null,
    ) = blocklistRepository.logScreeningExemption(
        number = number,
        isCall = isCall,
        smsBody = smsBody,
        matchReason = matchReason,
        type = type,
        confidence = confidence,
        timestamp = timestamp,
        ruleId = ruleId,
        pipelineDiagnostic = pipelineDiagnostic,
    )

    suspend fun logScreeningDiagnostic(
        number: String,
        isCall: Boolean = true,
        smsBody: String? = null,
        pipelineDiagnostic: String,
        timestamp: Long = System.currentTimeMillis(),
    ) = blocklistRepository.logScreeningDiagnostic(
        number = number,
        isCall = isCall,
        smsBody = smsBody,
        pipelineDiagnostic = pipelineDiagnostic,
        timestamp = timestamp,
    )

    @Suppress("LongParameterList")
    suspend fun enqueuePendingBlockedCallLog(
        idempotencyKey: String,
        number: String,
        isCall: Boolean = true,
        smsBody: String? = null,
        matchReason: String = "",
        confidence: Int = 100,
        timestamp: Long = System.currentTimeMillis(),
        ruleId: Long? = null,
        pipelineDiagnostic: String? = null,
        origid: String? = null,
        simLabel: String? = null,
    ) = blocklistRepository.enqueuePendingBlockedCallLog(
        idempotencyKey = idempotencyKey,
        number = number,
        isCall = isCall,
        smsBody = smsBody,
        matchReason = matchReason,
        confidence = confidence,
        timestamp = timestamp,
        ruleId = ruleId,
        pipelineDiagnostic = pipelineDiagnostic,
        origid = origid,
        simLabel = simLabel,
    )

    suspend fun flushPendingBlockedCallLogs(): Int = blocklistRepository.flushPendingBlockedCallLogs()

    /** Fills in which SIM logged calls came in on ([BlocklistRepository.fillCallSims]); a month back unless [since] says. */
    suspend fun fillCallSims(since: Long = System.currentTimeMillis() - SIM_LOOK_BACK_MS): Int = blocklistRepository.fillCallSims(since)

    /** Finds the SIM of a call logged at [loggedAt]. The phone's own call log has it only once the call is over, so this looks again after each of [waits]. */
    suspend fun awaitCallSim(
        loggedAt: Long,
        waits: List<Long> = SIM_LOOKUP_WAITS,
    ) {
        try {
            var missing = fillCallSims(since = loggedAt)
            for (wait in waits) {
                if (missing == 0) return
                delay(wait)
                missing = fillCallSims(since = loggedAt)
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            // The Blocked log looks again when it's opened.
            android.util.Log.w("SpamRepository", "Couldn't read which SIM a blocked call came in on", failure)
        }
    }

    suspend fun getPendingBlockedCallLogCount(): Int = blocklistRepository.getPendingBlockedCallLogCount()

    fun getBlockedCalls(): Flow<List<BlockedCall>> = blocklistRepository.getBlockedCalls()

    suspend fun readBlockedCallsBatch(
        beforeTimestamp: Long,
        beforeId: Long,
        limit: Int,
    ): List<BlockedCall> = blocklistRepository.readBlockedCallsBatch(beforeTimestamp, beforeId, limit)

    fun observeBlockedCallsForNumber(number: String): Flow<List<BlockedCall>> = blocklistRepository.observeBlockedCallsForNumber(number)

    fun observeRecentLog(limit: Int): Flow<List<BlockedCall>> = blocklistRepository.observeRecentLog(limit)

    fun pageBlockedCalls(filter: LogFilter): PagingSource<Int, BlockedCall> = blocklistRepository.pageBlockedCalls(filter)

    fun pageGroupedBlockedCalls(filter: LogFilter): PagingSource<Int, BlockedCallGroup> = blocklistRepository.pageGroupedBlockedCalls(filter)

    fun observeLogReasonCodes(): Flow<List<String>> = blocklistRepository.observeLogReasonCodes()

    fun observeLogCount(): Flow<Int> = blocklistRepository.observeLogCount()

    fun observeLogCallCount(): Flow<Int> = blocklistRepository.observeLogCallCount()

    fun observeLogSmsCount(): Flow<Int> = blocklistRepository.observeLogSmsCount()

    fun observeLogReasonCounts(): Flow<List<LogAggregate>> = blocklistRepository.observeLogReasonCounts()

    fun observeLogReasonCountsSince(since: Long): Flow<List<LogAggregate>> = blocklistRepository.observeLogReasonCountsSince(since)

    fun observeLogHourCounts(): Flow<List<LogAggregate>> = blocklistRepository.observeLogHourCounts()

    fun observeLogDayCounts(since: Long): Flow<List<LogAggregate>> = blocklistRepository.observeLogDayCounts(since)

    fun observeLogNumberCounts(limit: Int): Flow<List<LogAggregate>> = blocklistRepository.observeLogNumberCounts(limit)

    fun observeLogAreaCodeCounts(limit: Int): Flow<List<LogAggregate>> = blocklistRepository.observeLogAreaCodeCounts(limit)

    fun observeLogNanpSightingsSince(
        since: Long,
        limit: Int,
    ): Flow<List<NumberSighting>> = blocklistRepository.observeLogNanpSightingsSince(since, limit)

    fun observeLogCountBetween(
        start: Long,
        end: Long,
    ): Flow<Int> = blocklistRepository.observeLogCountBetween(start, end)

    fun getBlockedCallsByReasonCode(reasonCode: BlockReasonCode): Flow<List<BlockedCall>> = blocklistRepository.getBlockedCallsByReasonCode(reasonCode)

    fun getBlockedCallsOnly(): Flow<List<BlockedCall>> = blocklistRepository.getBlockedCallsOnly()

    fun getBlockedSmsOnly(): Flow<List<BlockedCall>> = blocklistRepository.getBlockedSmsOnly()

    fun getTotalBlockedCount(): Flow<Int> = blocklistRepository.getTotalBlockedCount()

    fun getBlockedCountSince(since: Long): Flow<Int> = blocklistRepository.getBlockedCountSince(since)

    fun getBlockedCountSinceByType(
        since: Long,
        isCall: Boolean,
    ): Flow<Int> = blocklistRepository.getBlockedCountSinceByType(since, isCall)

    fun getBlockedCountBetween(
        start: Long,
        end: Long,
    ): Flow<Int> = blocklistRepository.getBlockedCountBetween(start, end)

    fun getAllSpamNumbers(): Flow<List<SpamNumber>> = blocklistRepository.getAllSpamNumbers()

    fun observeNumber(number: String): Flow<SpamNumber?> = blocklistRepository.observeNumber(number)

    /**
     * Emits each time one of the lists a number's verdict is read from changes:
     * spam and block rows, the allow list, never-calls marks, and the prefix,
     * wildcard and pattern rules. Nothing is emitted for the lists as they are now.
     */
    fun observeRuleChanges(): Flow<Unit> =
        db.invalidationTracker
            .createFlow(
                "spam_numbers",
                "spam_prefixes",
                "whitelist",
                "inbound_only_numbers",
                "wildcard_rules",
                "hash_wildcard_rules",
                emitInitialState = false,
            ).map { }

    fun pageSpamNumbers(
        type: DatabaseTypeFilter,
        source: DatabaseSourceFilter,
        trending: Collection<String> = emptyList(),
    ): PagingSource<Int, SpamNumber> = blocklistRepository.pageSpamNumbers(type.key, source.key, trending)

    fun getUserBlockedNumbers(): Flow<List<SpamNumber>> = blocklistRepository.getUserBlockedNumbers()

    fun observeUserBlockedHitCounts(): Flow<Map<String, Int>> = blocklistRepository.observeUserBlockedHitCounts()

    suspend fun getSpamCount(): Int = blocklistRepository.getSpamCount()

    fun observeSpamCount(): Flow<Int> = blocklistRepository.observeSpamCount()

    suspend fun clearCallLog() = blocklistRepository.clearCallLog()

    suspend fun clearCallLogUndoable() = blocklistRepository.clearCallLogUndoable()

    suspend fun restoreCallLog(calls: List<BlockedCall>) = blocklistRepository.restoreCallLog(calls)

    suspend fun deleteBlockedCall(call: BlockedCall) = blocklistRepository.deleteBlockedCall(call)

    suspend fun insertBlockedCall(call: BlockedCall) = blocklistRepository.insertBlockedCall(call)

    // ── Search ─────────────────────────────────────────────────────────
    fun pageSearchNumbers(query: String): PagingSource<Int, SpamNumber> = blocklistRepository.pageSearchNumbers(query)

    fun observeSearchCount(query: String): Flow<Int> = blocklistRepository.observeSearchCount(query)

    // ── Whitelist management ───────────────────────────────────────────
    fun getAllWhitelist(): Flow<List<WhitelistEntry>> = blocklistRepository.getAllWhitelist()

    /** Emergency subset — used by the dedicated Emergency Contacts tab. */
    fun getEmergencyContacts(): Flow<List<WhitelistEntry>> = blocklistRepository.getEmergencyContacts()

    suspend fun addToWhitelist(
        number: String,
        description: String = "",
        isEmergency: Boolean = false,
        expiresAt: Long? = null,
        rangeDigits: Int? = null,
        keepLocal: Boolean = false,
        name: String? = null,
        reminder: String? = null,
    ) = blocklistRepository.addToWhitelist(number, description, isEmergency, expiresAt, rangeDigits, keepLocal, name, reminder)

    suspend fun removeFromWhitelist(entry: WhitelistEntry) = blocklistRepository.removeFromWhitelist(entry)

    /** Set a trusted entry's private name, note and (unless null) reminder; returns the entry as it was, for an Undo. */
    suspend fun setWhitelistName(
        id: Long,
        name: String,
        note: String,
        reminder: String? = null,
    ): WhitelistEntry? = blocklistRepository.setWhitelistName(id, name, note, reminder)

    /** Point a trusted entry at a photo file ("" for none); returns the file it named before, or null when it's gone. */
    suspend fun setWhitelistPhoto(
        id: Long,
        photoFile: String,
    ): String? = blocklistRepository.setWhitelistPhoto(id, photoFile)

    /** Point a trusted entry at a ring sound file ("" for none); returns the file it named before, or null when it's gone. */
    suspend fun setWhitelistRing(
        id: Long,
        ringFile: String,
    ): String? = blocklistRepository.setWhitelistRing(id, ringFile)

    /** Puts a photo and ring sound back on [number]'s entry when it has none, after a restore replaced the list. */
    internal suspend fun restoreTrustedMedia(
        number: String,
        photoFile: String,
        ringFile: String,
    ) = blocklistRepository.restoreTrustedMedia(number, photoFile, ringFile)

    /** Deletes the photo and sound files that no trusted entry names any more, and senior care doesn't either. */
    suspend fun forgetUnusedTrustedMedia(): Int = blocklistRepository.forgetUnusedTrustedMedia(alsoNamed = seniorCareFiles())

    /** Deletes the files of [removed] trusted entries, once their Undo is over. The [held] ones wait for another Undo. */
    suspend fun forgetTrustedMediaOf(
        removed: List<WhitelistEntry>,
        held: Set<String> = emptySet(),
    ) = blocklistRepository.forgetTrustedMediaFiles(removed.flatMap { listOf(it.photoFile, it.ringFile) }, alsoNamed = seniorCareFiles() + held)

    /** Deletes a photo or sound [file] unless a trusted entry or senior care still names it, or it's [held] for an Undo. */
    suspend fun forgetTrustedMediaFile(
        file: String,
        held: Set<String> = emptySet(),
    ) = blocklistRepository.forgetTrustedMediaFiles(listOf(file), alsoNamed = seniorCareFiles() + held)

    private suspend fun seniorCareFiles(): Set<String> = SeniorCareSettings.from(readPrefsSnapshot()).storedFiles

    /** The live trusted entry for [number], private text opened, or null. Not for screening. */
    suspend fun trustedEntryFor(number: String): WhitelistEntry? = blocklistRepository.trustedEntryFor(number)

    /** The private name the user gave [number] on the trusted list, or null. See [CallerDisplayName]. */
    suspend fun privateNameFor(number: String): String? = blocklistRepository.privateNameFor(number)

    /** [privateNameFor] for many numbers, keyed by the number as given. */
    suspend fun privateNamesFor(numbers: Collection<String>): Map<String, String> = blocklistRepository.privateNamesFor(numbers)

    suspend fun getPermanentWhitelist(): List<WhitelistEntry> = blocklistRepository.getPermanentWhitelist()

    suspend fun importTrustedEntries(entries: List<TrustedTransferEntry>) = blocklistRepository.importTrustedEntries(entries)

    /** Toggle emergency flag on an existing whitelist entry without deleting it. */
    suspend fun setWhitelistEmergency(
        id: Long,
        emergency: Boolean,
    ) = blocklistRepository.setWhitelistEmergency(id, emergency)

    /** Let an entry also allow the numbers that differ only in their last [rangeDigits] digits (0 for the exact number). */
    suspend fun setWhitelistRange(
        id: Long,
        rangeDigits: Int,
    ) = blocklistRepository.setWhitelistRange(id, rangeDigits)

    val dismissedRuleConflictKeys: Flow<Set<String>> = settingsRepository.dismissedRuleConflictKeys

    suspend fun dismissRuleConflict(key: String) = settingsRepository.dismissRuleConflict(key)

    // ── Hot list (30-minute trending sync) ────────────────────────────
    suspend fun replaceHotList(
        numbers: List<SpamNumber>,
        recordTrending: Boolean = true,
        appliedAt: Long = System.currentTimeMillis(),
    ) = syncRepository.replaceHotList(numbers, recordTrending, appliedAt)

    internal suspend fun hasAppliedHotList(): Boolean = settingsRepository.hasAppliedHotList()

    internal suspend fun readHotDataHealth(): HotDataHealth = settingsRepository.readHotDataHealth()

    internal suspend fun recordHotDataHealth(
        lastGoodTimestamp: Long?,
        update: HotDataHealthUpdate,
    ) = settingsRepository.recordHotDataHealth(lastGoodTimestamp, update)

    // ── Feed transport trust (certificate pins) ───────────────────────
    internal suspend fun recordFeedTrust(failed: Boolean) = settingsRepository.recordFeedTrust(failed)

    internal suspend fun readFeedTrustFailedAt(): Long = settingsRepository.readFeedTrustFailedAt()

    internal suspend fun readLastDataSha(): String? = settingsRepository.readLastDataSha()

    // ── Caller-name screening observation ────────────────────────────
    internal suspend fun readFeedTrustNoticeVersion(): Int? = settingsRepository.readFeedTrustNoticeVersion()

    internal suspend fun recordFeedTrustNoticeVersion(version: Int) = settingsRepository.recordFeedTrustNoticeVersion(version)

    // ── Auto-cleanup ──────────────────────────────────────────────────
    suspend fun cleanupOldLogs() = blocklistRepository.cleanupOldLogs()

    // ── SMS keyword rules ────────────────────────────────────────────
    fun getAllKeywordRules(): Flow<List<SmsKeywordRule>> = blocklistRepository.getAllKeywordRules()

    suspend fun addKeywordRule(
        keyword: String,
        caseSensitive: Boolean = false,
        description: String = "",
        schedule: TimeSchedule = TimeSchedule(),
        ignoreAccents: Boolean = false,
    ) = blocklistRepository.addKeywordRule(keyword, caseSensitive, description, schedule, ignoreAccents)

    suspend fun addKeywordPreset(preset: KeywordPreset): Int = blocklistRepository.addKeywordPreset(preset)

    /** Adds the [entries] the list doesn't have yet and returns the new rules' ids. */
    suspend fun importKeywordRules(entries: List<KeywordTransferEntry>): List<Long> = blocklistRepository.importKeywordRules(entries)

    suspend fun removeKeywordRules(ids: List<Long>) = blocklistRepository.removeKeywordRules(ids)

    suspend fun deleteKeywordRule(rule: SmsKeywordRule) = blocklistRepository.deleteKeywordRule(rule)

    suspend fun toggleKeywordRule(
        id: Long,
        enabled: Boolean,
    ) = blocklistRepository.toggleKeywordRule(id, enabled)

    fun invalidateRestoredRuleCaches() {
        spamRepositoryImpl.invalidateWildcardCache()
        spamRepositoryImpl.invalidateKeywordCache()
        // Range (hash-wildcard) rules are also restored, and RANGE_RULES is a
        // default restore section — without this the HashWildcardChecker keeps
        // screening with the pre-restore rule set until the process restarts.
        spamRepositoryImpl.invalidateHashWildcardCache()
        spamRepositoryImpl.invalidateOwnBlockCache()
    }

    /**
     * Run [block] inside a single Room transaction on this repository's own
     * database, so a multi-step mutation (e.g. backup restore's clear +
     * re-insert) commits or rolls back atomically. Uses the repo's actual
     * AppDatabase — the production singleton in the app, or an injected
     * in-memory database under test — so nested DAO calls join the transaction.
     * The callers (blocklist import, restore) change the user's blocks, so the
     * screening copy of them is dropped after the commit.
     */
    suspend fun <T> runInTransaction(block: suspend () -> T): T = db.withTransaction { block() }.also { spamRepositoryImpl.invalidateOwnBlockCache() }

    // ── Search log ───────────────────────────────────────────────────
    fun searchLog(query: String): Flow<List<BlockedCall>> = blocklistRepository.searchLog(query)

    fun normalizeNumber(number: String): String = canonicalizer().canonicalizePhone(number)

    /**
     * [normalizeNumber] for a text's sender: "" for a name or an email address,
     * where the digits inside ("BANK2125551234") are somebody else's number. A
     * block, an allow, a report or a name goes by this one.
     */
    fun senderPhoneNumber(sender: String): String = if (PhoneIdentityCanonicalizer.isPhoneSender(sender)) normalizeNumber(sender) else ""

    fun normalizeSenderIdentity(sender: String): String = canonicalizer().canonicalizeIdentity(sender)
}

/**
 * Normalize a raw phone string into the canonical form used everywhere
 * downstream. Strips whitespace, parentheses, punctuation, then keeps
 * **only ASCII '0'..'9'** digits — explicitly NOT `Char.isDigit()` which
 * accepts Arabic-Indic (٠-٩), fullwidth (０-９), and other Unicode digit
 * classes. Allowing those would let a crafted caller-ID bypass exact
 * blocklist matches and prefix rules by sending the same number in a
 * visually-identical but byte-different form. Carrier dialers strip
 * non-ASCII digits before placing a call, so this is the right contract.
 *
 * A leading `+` is preserved; everything else (including embedded `+`,
 * shortcode markers, USSD `#`/`*`) is dropped. Empty result means the
 * caller had no usable digits.
 *
 * Lives as a top-level internal function so JVM unit tests can exercise
 * the canonicalisation without standing up a SpamRepository (and the
 * Context it requires).
 */
internal fun normalizePhoneNumber(number: String): String {
    if (number.length > MAX_RAW_PHONE_NUMBER_LENGTH) return ""
    val digits = StringBuilder(MAX_E164_DIGITS)
    var firstMeaningfulCharacter: Char? = null
    var hasTooManyDigits = false
    for (ch in number) {
        if (!ch.isPhoneFormatControl() && !ch.isWhitespace()) {
            firstMeaningfulCharacter = ch
            break
        }
    }
    for (ch in number) {
        if (ch in '0'..'9') {
            if (digits.length >= MAX_E164_DIGITS) {
                hasTooManyDigits = true
                break
            }
            digits.append(ch)
        }
    }
    return when {
        hasTooManyDigits || digits.isEmpty() -> ""
        firstMeaningfulCharacter == '+' -> "+$digits"
        else -> digits.toString()
    }
}

/** How many rows a search of the blocked log shows. */
internal const val LOG_SEARCH_LIMIT = 100

private const val MAX_E164_DIGITS = 15
private const val MAX_RAW_PHONE_NUMBER_LENGTH = 256

/**
 * Escape the SQL LIKE wildcard characters so user-typed `%` or `_` is
 * treated literally (prevents a blank/"%" search from returning the
 * whole table). Paired with an ESCAPE '\' clause on the Room queries.
 */
internal fun escapeLikeQuery(query: String): String = query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

/**
 * Bridge between the new [BlockResult] type returned by the checker
 * pipeline and the older [SpamCheckResult] shape consumed by the rest
 * of the app (UI, service, notification code). Keeps the checker
 * internals decoupled from legacy call sites.
 */
internal fun BlockResult.toSpamCheckResult(): SpamCheckResult = toSpamCheckResult(null)

internal fun BlockResult.toSpamCheckResult(diagnostics: ScreeningDiagnostics?): SpamCheckResult =
    SpamCheckResult(
        isSpam = shouldBlock,
        matchSource = matchSource,
        type = type,
        description = description,
        confidence = confidence,
        reasonCode = reasonCode,
        ruleId = ruleId,
        screeningDiagnostics = diagnostics,
        signals = signals,
        trustedReminder = trustedReminder,
        trustedPhoto = trustedPhoto,
    )

internal fun sanitizeDatabaseNumbers(
    databaseNumbers: Collection<SpamNumberJson>,
    normalizeNumber: (String) -> String,
    preservedUserBlockedNumbers: Map<String, Long?>,
    blockedAtByNumber: Map<String, Long> = emptyMap(),
): List<SpamNumber> =
    databaseNumbers.mapNotNull { json ->
        val normalizedNumber = normalizeNumber(json.number)
        if (normalizedNumber.isBlank()) {
            null
        } else {
            val evidence = json.evidence.ifEmpty { synthesizedDatabaseEvidence(json) }
            SpamNumber(
                number = normalizedNumber,
                type = json.type.trim().ifBlank { "unknown" },
                reports = json.reports.coerceAtLeast(1),
                firstSeen = json.firstSeen,
                lastSeen = json.lastSeen,
                description = json.description.trim(),
                source = "github",
                evidenceJson = SourceEvidenceCodec.encode(evidence),
                evidenceExpiresAt = SourceEvidenceCodec.rowExpiry(evidence),
                isUserBlocked = normalizedNumber in preservedUserBlockedNumbers,
                expiresAt = preservedUserBlockedNumbers[normalizedNumber],
                blockedAt = blockedAtByNumber[normalizedNumber]?.takeIf { normalizedNumber in preservedUserBlockedNumbers },
            )
        }
    }

/**
 * Evidence for a row the pipeline published without an evidence list of its
 * own. A row that came from community reports says so. Its tier comes from
 * the row's total report count, which includes legacy complaint counts, so
 * it describes the row, not independent community corroboration.
 */
private fun synthesizedDatabaseEvidence(json: SpamNumberJson): List<SourceEvidenceJson> {
    val tier = if (json.reports >= 2) "corroborated" else "unverified"
    val database =
        SourceEvidenceJson(
            sourceId = "github_database",
            evidenceType = "aggregate_database",
            license = "CallShield database terms",
            attribution = "CallShield maintained spam database",
            firstSeen = json.firstSeen,
            lastSeen = json.lastSeen,
            confidenceTier = tier,
            parserVersion = "legacy-v1",
        )
    if (json.sources.none { it == "community" || it == "community_reports" }) return listOf(database)
    return listOf(
        database,
        SourceEvidenceJson(
            sourceId = "community_reports",
            evidenceType = "user_report",
            license = "CallShield community report policy",
            attribution = "CallShield users",
            firstSeen = json.firstSeen,
            lastSeen = json.lastSeen,
            confidenceTier = tier,
            parserVersion = "community-v2",
        ),
    )
}

internal fun mergeHotListNumbers(
    hotNumbers: Collection<SpamNumber>,
    existingByNumber: Map<String, SpamNumber>,
    now: Long = System.currentTimeMillis(),
): List<SpamNumber> =
    hotNumbers.mapNotNull { hotNumber ->
        when (val existing = existingByNumber[hotNumber.number]) {
            null -> {
                hotNumber
            }

            else -> {
                // Never let ephemeral hot-list data overwrite a stronger row from
                // the main database. If we already know this number from GitHub or
                // from a user-owned entry, keep that record and skip the hot insert.
                // A database row whose evidence has all expired blocks nothing, so
                // the hot entry takes its place (the unique number index replaces it).
                // The expiry comes from the row's evidence, not the stored value, so a
                // row stored by 1.10.0 isn't replaced before its one-time fix runs.
                if (existing.source == "github" && existing.withCurrentEvidenceExpiry().activeDecision(now) == null) {
                    hotNumber.copy(
                        id = existing.id,
                        isUserBlocked = existing.isUserBlocked,
                        expiresAt = existing.expiresAt,
                        blockedAt = existing.blockedAt,
                    )
                } else if (existing.source != "hot_list") {
                    null
                } else {
                    hotNumber.copy(
                        id = existing.id,
                        isUserBlocked = existing.isUserBlocked,
                        expiresAt = existing.expiresAt,
                        blockedAt = existing.blockedAt,
                        evidenceJson = hotNumber.evidenceJson,
                        evidenceExpiresAt = hotNumber.evidenceExpiresAt,
                    )
                }
            }
        }
    }

internal sealed interface SpamNumberWhitelistResolution {
    data object None : SpamNumberWhitelistResolution

    data class Update(
        val number: SpamNumber,
    ) : SpamNumberWhitelistResolution

    data class Delete(
        val number: SpamNumber,
    ) : SpamNumberWhitelistResolution
}

internal fun resolveSpamNumberForWhitelist(existing: SpamNumber?): SpamNumberWhitelistResolution {
    if (existing == null || !existing.isUserBlocked) {
        return SpamNumberWhitelistResolution.None
    }

    return if (existing.source == "user") {
        SpamNumberWhitelistResolution.Delete(existing)
    } else {
        SpamNumberWhitelistResolution.Update(existing.copy(isUserBlocked = false, expiresAt = null, blockedAt = null))
    }
}
