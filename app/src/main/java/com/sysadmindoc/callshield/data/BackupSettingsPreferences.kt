package com.sysadmindoc.callshield.data

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import com.squareup.moshi.Types
import com.sysadmindoc.callshield.data.BackupRestore.BackupCallTimeLimit
import com.sysadmindoc.callshield.data.BackupRestore.BackupCallerLabel
import com.sysadmindoc.callshield.data.BackupRestore.BackupExternalBlocklist
import com.sysadmindoc.callshield.data.BackupRestore.BackupSettings
import com.sysadmindoc.callshield.data.model.CallerLabelCategory
import com.sysadmindoc.callshield.data.model.ExternalBlocklistSubscription
import com.sysadmindoc.callshield.data.remote.FeedMirror
import com.sysadmindoc.callshield.data.repository.DB_PREFIX_MIN_MATCHES_DEFAULT
import com.sysadmindoc.callshield.data.repository.callTimeLimitSettings
import com.sysadmindoc.callshield.data.repository.coerceDbPrefixMinMatches
import com.sysadmindoc.callshield.data.repository.sanitizeAppTheme
import com.sysadmindoc.callshield.service.AnswerHangUpController
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Settings half of a backup: reading the DataStore snapshot into a
// BackupSettings, bounding what a (possibly hostile) backup carries, and
// writing it back. Pure functions over Preferences, kept out of BackupRestore
// so each file stays readable.

/** At most this many lists come in from one backup. */
private const val MAX_RESTORED_EXTERNAL_BLOCKLISTS = 50
private const val MAX_EXTERNAL_BLOCKLIST_LABEL_LENGTH = 100

/** All the labels a backup's file lists may bring in together. */
private const val MAX_RESTORED_FILE_LABELS = 2 * CallerLabelListParser.MAX_LABEL_LIST_ROWS
private const val MIN_LABEL_NUMBER_LENGTH = 3
private const val MAX_LABEL_NUMBER_LENGTH = 32
private val LABEL_LIST_FORMATS = setOf("csv", "json", ExternalBlocklistSubscription.FORMAT_YACB)

/** The ids the app gives lists: [ExternalBlocklistParser.idForUrl]'s 16 hex digits. */
private val fileListId = Regex("[0-9a-f]{16}")

// The same JSON SettingsRepository keeps the subscriptions in.
private val externalBlocklistsAdapter =
    JsonMoshi.shared
        .adapter<List<ExternalBlocklistSubscription>>(
            Types.newParameterizedType(List::class.java, ExternalBlocklistSubscription::class.java),
        )

internal fun Preferences.externalBlocklistSubscriptions(): List<ExternalBlocklistSubscription> =
    this[SpamRepository.KEY_EXTERNAL_BLOCKLIST_SUBSCRIPTIONS]
        ?.takeIf { it.isNotBlank() }
        ?.let { raw -> runCatching { externalBlocklistsAdapter.fromJson(raw) }.getOrNull() }
        .orEmpty()
        // A label list imported from a file is the one kind of list without a link.
        .filter { it.id.isNotBlank() && (it.url.isNotBlank() || it.isLabelList) }

/** What tells two lists apart, the same way [BackupExternalBlocklist.key] does. */
private val ExternalBlocklistSubscription.backupKey: String get() = url.ifBlank { "file:$id" }

internal fun clampHangUpDelaySeconds(value: Int?): Int =
    value?.coerceIn(
        AnswerHangUpController.MIN_DELAY_SECONDS,
        AnswerHangUpController.MAX_DELAY_SECONDS,
    ) ?: AnswerHangUpController.DEFAULT_DELAY_SECONDS

/** The stored value for [key], or [default] when it was never written. */
private fun <T> Preferences.valueOr(
    key: Preferences.Key<T>,
    default: T,
): T = this[key] ?: default

@Suppress("LongMethod")
internal fun Preferences.toBackupSettings(): BackupSettings =
    BackupSettings(
        blockCallsEnabled = valueOr(SpamRepository.KEY_BLOCK_CALLS, true),
        blockSmsEnabled = valueOr(SpamRepository.KEY_BLOCK_SMS, true),
        blockUnknownEnabled = valueOr(SpamRepository.KEY_BLOCK_UNKNOWN, false),
        stirShakenEnabled = valueOr(SpamRepository.KEY_STIR_SHAKEN, true),
        stirTrustedAllowEnabled = this[SpamRepository.KEY_STIR_TRUSTED_ALLOW],
        stirTrustedAllowChosen = SpamRepository.KEY_STIR_TRUSTED_ALLOW in this,
        contactVerifyWarningEnabled = valueOr(SpamRepository.KEY_CONTACT_VERIFY_WARNING, true),
        autoMuteLowConfidenceEnabled = valueOr(SpamRepository.KEY_AUTOMUTE_LOW_CONFIDENCE, false),
        neighborSpoofEnabled = valueOr(SpamRepository.KEY_NEIGHBOR_SPOOF, true),
        heuristicsEnabled = valueOr(SpamRepository.KEY_HEURISTICS, true),
        smsContentEnabled = valueOr(SpamRepository.KEY_SMS_CONTENT, true),
        smsBurstEnabled = valueOr(SpamRepository.KEY_SMS_BURST, true),
        urlhausStripQueryEnabled = valueOr(SpamRepository.KEY_URL_STRIP_QUERY, true),
        urlhausRemoteLookupEnabled = valueOr(SpamRepository.KEY_REMOTE_URL_LOOKUP, false),
        liveCallerEnrichmentEnabled = valueOr(SpamRepository.KEY_LIVE_CALLER_ENRICHMENT, false),
        phoneBlockLookupEnabled = valueOr(SpamRepository.KEY_PHONEBLOCK_LOOKUP, false),
        contactWhitelistEnabled = valueOr(SpamRepository.KEY_CONTACT_WHITELIST, true),
        contactsOnlyEnabled = valueOr(SpamRepository.KEY_CONTACTS_ONLY, false),
        dbPrefixExpansionEnabled = valueOr(SpamRepository.KEY_DB_PREFIX_EXPANSION, false),
        dbPrefixMinMatches = valueOr(SpamRepository.KEY_DB_PREFIX_MIN_MATCHES, DB_PREFIX_MIN_MATCHES_DEFAULT),
        aggressiveModeEnabled = valueOr(SpamRepository.KEY_AGGRESSIVE_MODE, false),
        answeredCallerTrustEnabled = valueOr(SpamRepository.KEY_ANSWERED_CALLER_TRUST, true),
        answeredCallerThreshold =
            valueOr(SpamRepository.KEY_ANSWERED_CALLER_THRESHOLD, CallbackDetector.DEFAULT_ANSWERED_CALLER_THRESHOLD),
        answeredCallerWindowDays =
            valueOr(SpamRepository.KEY_ANSWERED_CALLER_WINDOW_DAYS, CallbackDetector.DEFAULT_ANSWERED_CALLER_WINDOW_DAYS),
        emergencyCallbackGraceEnabled = valueOr(SpamRepository.KEY_EMERGENCY_CALLBACK_GRACE, true),
        emergencyCallbackWindowMinutes =
            valueOr(SpamRepository.KEY_EMERGENCY_CALLBACK_WINDOW_MINUTES, CallbackDetector.DEFAULT_EMERGENCY_CALLBACK_WINDOW_MINUTES),
        timeBlockEnabled = valueOr(SpamRepository.KEY_TIME_BLOCK, false),
        timeBlockStartHour = valueOr(SpamRepository.KEY_TIME_BLOCK_START, 22),
        timeBlockEndHour = valueOr(SpamRepository.KEY_TIME_BLOCK_END, 7),
        frequencyEscalationEnabled = valueOr(SpamRepository.KEY_FREQ_ESCALATION, true),
        frequencyThreshold = valueOr(SpamRepository.KEY_FREQ_THRESHOLD, 3),
        autoCleanupEnabled = valueOr(SpamRepository.KEY_AUTO_CLEANUP, false),
        cleanupDays = valueOr(SpamRepository.KEY_CLEANUP_DAYS, 30),
        mlScorerEnabled = valueOr(SpamRepository.KEY_ML_SCORER, true),
        rcsFilterEnabled = valueOr(SpamRepository.KEY_RCS_FILTER, true),
        postCallScreenEnabled = valueOr(SpamRepository.KEY_POST_CALL_SCREEN, false),
        silentVoicemailEnabled = valueOr(SpamRepository.KEY_SILENT_VOICEMAIL, false),
        answerHangUpEnabled = valueOr(SpamRepository.KEY_ANSWER_HANG_UP, false),
        hangUpDelaySeconds = clampHangUpDelaySeconds(this[SpamRepository.KEY_HANG_UP_DELAY_SECONDS]),
        hardBlockStyle = HardBlockStyle.fromStorageKey(this[SpamRepository.KEY_HARD_BLOCK_STYLE]).storageKey,
        pushAlertEnabled = valueOr(SpamRepository.KEY_PUSH_ALERT, true),
        pushAlertDisabledPackages = (this[SpamRepository.KEY_PUSH_ALERT_DISABLED] ?: emptySet()).sorted(),
        regionBlockEnabled = valueOr(SpamRepository.KEY_REGION_BLOCK, false),
        allowedRegions =
            RegionRules.normalizeRegionCodes(this[SpamRepository.KEY_ALLOWED_REGIONS].orEmpty()).sorted(),
        cnapBlockPatterns =
            RegionRules.normalizeNamePatterns(this[SpamRepository.KEY_CNAP_BLOCK_PATTERNS].orEmpty()).sorted(),
        categoryCallActions =
            CategoryCallPolicy.sanitize(this[SpamRepository.KEY_CATEGORY_CALL_ACTIONS].orEmpty()).sorted(),
        selectedContactGroups =
            ContactGroupCatalog
                .preserveScope(this[SpamRepository.KEY_SELECTED_CONTACT_GROUPS].orEmpty())
                .sorted(),
        outgoingRiskWarningEnabled = valueOr(SpamRepository.KEY_OUTGOING_RISK_WARNING, false),
        activeProfileName = this[SpamRepository.KEY_ACTIVE_PROFILE],
        // Preserve "never customized" as null: resolving the default
        // set into a concrete list here (and writing it back on
        // restore) permanently pinned the defaults, so sources added
        // to the catalog later never auto-enabled for restored users.
        // Mirrors the pushAlertDisabledPackages empty->remove pattern.
        notificationScreeningPackages =
            this[SpamRepository.KEY_NOTIFICATION_SCREENING_PACKAGES]
                ?.let { NotificationScreeningSources.enabledPackages(it).sorted() },
        enabledRegulatoryPrefixes =
            RegulatoryPrefix.entries
                .filter { this[it.key] == true }
                .map { it.key.name }
                .sorted(),
        disabledRegulatoryPrefixes =
            RegulatoryPrefix.entries
                .filter { it.onByDefaultAtHome && this[it.key] == false }
                .map { it.key.name }
                .sorted(),
        meetingModeEnabled = valueOr(SpamRepository.KEY_MEETING_MODE, false),
        meetingModeApps = this[SpamRepository.KEY_MEETING_MODE_APPS].orEmpty().sorted(),
        meetingModeCalendarEnabled = valueOr(SpamRepository.KEY_MEETING_MODE_CALENDAR, false),
        outgoingCallHoldEnabled = valueOr(SpamRepository.KEY_OUTGOING_CALL_HOLD, false),
        blockInternationalEnabled = valueOr(SpamRepository.KEY_BLOCK_INTERNATIONAL, false),
        internationalAllowed = InternationalCalls.normalizeAllowed(this[SpamRepository.KEY_INTERNATIONAL_ALLOWED].orEmpty()).sorted(),
        appTheme = sanitizeAppTheme(this[SpamRepository.KEY_APP_THEME]),
        appUpdateChecksEnabled = valueOr(SpamRepository.KEY_APP_UPDATE_CHECKS, false),
        strictOfflineEnabled = valueOr(SpamRepository.KEY_STRICT_OFFLINE, false),
        feedMirrorUrl = this[SpamRepository.KEY_FEED_MIRROR_URL].orEmpty(),
        externalBlocklists =
            externalBlocklistSubscriptions().map {
                BackupExternalBlocklist(
                    url = it.url,
                    label = it.label,
                    enabled = it.enabled,
                    numberPlan = it.numberPlan,
                    catalogId = it.catalogId,
                    kind = it.kind,
                    format = it.format,
                    // A list with a link is known by it; only a file list needs its id.
                    id = if (it.isFromFile) it.id else "",
                    minReports = it.minReports,
                )
            },
        callTimeLimit =
            callTimeLimitSettings().let { limit ->
                BackupCallTimeLimit(
                    enabled = limit.enabled,
                    minutes = limit.minutes,
                    scope = limit.scope.storageKey,
                    trustedPersonName = limit.trustedPerson?.name.orEmpty(),
                    trustedPersonNumber = limit.trustedPerson?.number.orEmpty(),
                    strictUnknown = limit.strictUnknown,
                    ringTimeout = limit.ringTimeout,
                    ringTimeoutSeconds = limit.ringTimeoutSeconds,
                )
            },
        seniorCare = BackupRestore.BackupSeniorCare.of(SeniorCareSettings.from(this)),
        lockScreenCall = LockScreenCallSettings.from(this).toBackup(),
        messengerCallsOff = this[SpamRepository.KEY_MESSENGER_CALLS_OFF].orEmpty().sorted(),
        messengerCallDefaults =
            MessengerCallDefaults
                .decode(this[SpamRepository.KEY_MESSENGER_CALL_DEFAULTS])
                .map { (number, packageName) -> "$number=$packageName" },
        twoGCallNoticeEnabled = valueOr(SpamRepository.KEY_TWO_G_CALL_NOTICE, false),
        emergencyAlertStatusEnabled = valueOr(SpamRepository.KEY_EMERGENCY_ALERT_STATUS, false),
        hideCodesDuringCallsEnabled = valueOr(SpamRepository.KEY_HIDE_CODES_DURING_CALLS, false),
        remoteControlAppWarningEnabled = valueOr(SpamRepository.KEY_REMOTE_CONTROL_APP_WARNING, true),
    )

/**
 * The lists a backup may name: HTTPS addresses, normalized as when they were
 * added and each once, a label of sane length, and a number plan or catalog
 * id only when the catalog could have declared it.
 */
private fun sanitizeExternalBlocklists(lists: List<BackupExternalBlocklist>): List<BackupExternalBlocklist> {
    val keys = mutableSetOf<String>()
    var fileLabelBudget = MAX_RESTORED_FILE_LABELS
    return lists
        .mapNotNull { list ->
            val kind =
                if (list.kind == ExternalBlocklistSubscription.KIND_LABELS) {
                    ExternalBlocklistSubscription.KIND_LABELS
                } else {
                    ExternalBlocklistSubscription.KIND_BLOCKLIST
                }
            val format = list.format.takeIf { kind == ExternalBlocklistSubscription.KIND_LABELS && it in LABEL_LIST_FORMATS }.orEmpty()
            val link = list.url.ifBlank { list.labelListUrl.takeIf { kind == ExternalBlocklistSubscription.KIND_LABELS }.orEmpty() }
            if (link.isBlank()) {
                // A label list from a file: only its labels can bring it back.
                if (kind != ExternalBlocklistSubscription.KIND_LABELS || !fileListId.matches(list.id)) return@mapNotNull null
                val label = CallerLabelListParser.cleanLabel(list.label)
                val labels = sanitizeFileLabels(list.labels.orEmpty(), fileLabelBudget)
                if (label.isEmpty() || labels.isEmpty()) return@mapNotNull null
                fileLabelBudget -= labels.size
                return@mapNotNull BackupExternalBlocklist(
                    url = "",
                    label = label,
                    kind = kind,
                    format = format,
                    id = list.id,
                    labels = labels,
                )
            }
            val url = runCatching { ExternalBlocklistParser.validateHttpUrl(link) }.getOrNull() ?: return@mapNotNull null
            list.copy(
                url = url,
                label =
                    list.label
                        .trim()
                        .take(MAX_EXTERNAL_BLOCKLIST_LABEL_LENGTH)
                        .ifBlank { url.toHttpUrlOrNull()?.host.orEmpty() },
                numberPlan = list.numberPlan?.let(ListCatalog::usablePlanOrNull),
                catalogId = list.catalogId.takeIf(ListCatalog::isUsableId).orEmpty(),
                kind = kind,
                format = format,
                minReports = ExternalBlocklistSubscription.minReportsChoice(list.minReports),
                id = "",
                labels = null,
                labelListUrl = "",
            )
        }.filter { keys.add(it.key) }
}

/** A file list's labels as a backup may carry them: real numbers, clean labels, one per number, within [budget]. */
private fun sanitizeFileLabels(
    labels: List<BackupCallerLabel>,
    budget: Int,
): List<BackupCallerLabel> {
    val numbers = mutableSetOf<String>()
    return labels
        .asSequence()
        .mapNotNull { row ->
            val number = row.number.trim().takeIf { it.length in MIN_LABEL_NUMBER_LENGTH..MAX_LABEL_NUMBER_LENGTH } ?: return@mapNotNull null
            val category = CallerLabelCategory.fromRaw(row.category)
            val label = CallerLabelListParser.cleanLabel(row.label)
            if (label.isEmpty() && category == CallerLabelCategory.NEUTRAL) return@mapNotNull null
            BackupCallerLabel(number, label, category)
        }.filter { numbers.add(it.number) }
        .take(minOf(budget, CallerLabelListParser.MAX_LABEL_LIST_ROWS).coerceAtLeast(0))
        .toList()
}

/**
 * These settings with the phone's [current] lists kept as they are and the
 * backup's new ones added after them. A restore never drops a list, which
 * would leave its numbers with nothing to refresh or remove them. This is
 * where a backup's lists are checked; the phone's own are never re-checked,
 * since one added before addresses had to be HTTPS would fail and be dropped.
 */
internal fun BackupSettings.addingExternalBlocklistsTo(current: List<BackupExternalBlocklist>?): BackupSettings {
    val incoming = sanitizeExternalBlocklists(externalBlocklists ?: return this)
    val kept = current.orEmpty()
    val keptKeys = kept.map { it.key }.toSet()
    val added = incoming.filter { it.key !in keptKeys }.take(MAX_RESTORED_EXTERNAL_BLOCKLISTS)
    return copy(externalBlocklists = kept + added)
}

/** The sources of this phone's lists that [desired] leaves out, so their numbers can go too. */
internal fun Preferences.droppedExternalBlocklistSources(desired: BackupSettings?): List<String> {
    val keptKeys = desired?.externalBlocklists?.map { it.key }?.toSet() ?: return emptyList()
    return externalBlocklistSubscriptions().filter { it.backupKey !in keptKeys }.map { it.source }
}

internal fun BackupSettings.sanitized(): BackupSettings =
    copy(
        answeredCallerThreshold = answeredCallerThreshold.coerceIn(1, 10),
        answeredCallerWindowDays = answeredCallerWindowDays.coerceIn(1, 365),
        emergencyCallbackWindowMinutes = emergencyCallbackWindowMinutes.coerceIn(15, 360),
        timeBlockStartHour = BackupRestore.sanitizeScheduleHour(timeBlockStartHour),
        timeBlockEndHour = BackupRestore.sanitizeScheduleHour(timeBlockEndHour),
        frequencyThreshold = frequencyThreshold.coerceIn(1, 25),
        dbPrefixMinMatches = dbPrefixMinMatches.coerceDbPrefixMinMatches(),
        cleanupDays = cleanupDays.coerceIn(1, 365),
        hangUpDelaySeconds = clampHangUpDelaySeconds(hangUpDelaySeconds),
        hardBlockStyle = HardBlockStyle.fromStorageKey(hardBlockStyle).storageKey,
        pushAlertDisabledPackages =
            pushAlertDisabledPackages
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .sorted(),
        allowedRegions = RegionRules.normalizeRegionCodes(allowedRegions).sorted(),
        internationalAllowed = internationalAllowed?.let { InternationalCalls.normalizeAllowed(it).sorted() },
        cnapBlockPatterns = RegionRules.normalizeNamePatterns(cnapBlockPatterns).sorted(),
        categoryCallActions = CategoryCallPolicy.sanitize(categoryCallActions).sorted(),
        selectedContactGroups = ContactGroupCatalog.preserveScope(selectedContactGroups).sorted(),
        activeProfileName = activeProfileName?.trim()?.ifBlank { null },
        notificationScreeningPackages =
            notificationScreeningPackages
                ?.map { it.trim() }
                ?.filter { NotificationScreeningSources.sourceFor(it) != null }
                ?.distinct()
                ?.sorted(),
        enabledRegulatoryPrefixes =
            enabledRegulatoryPrefixes
                .map { it.trim() }
                .filter { name -> RegulatoryPrefix.entries.any { it.key.name == name } }
                .distinct()
                .sorted(),
        disabledRegulatoryPrefixes =
            disabledRegulatoryPrefixes
                .map { it.trim() }
                .filter { name -> RegulatoryPrefix.entries.any { it.key.name == name && it.onByDefaultAtHome } }
                .distinct()
                .sorted(),
        meetingModeApps =
            meetingModeApps
                .map { it.trim() }
                .filter { it in MeetingModeRegistry.MEETING_APPS }
                .distinct()
                .sorted(),
        // A theme or mirror this version can't use is dropped, leaving the current one.
        appTheme = appTheme?.takeIf { sanitizeAppTheme(it) == it },
        feedMirrorUrl = feedMirrorUrl?.let { if (it.isEmpty()) it else FeedMirror.normalize(it) },
        // Lists are checked where a backup's enter (addingExternalBlocklistsTo).
        // Here they are the phone's own as often as a backup's: a rollback or
        // an Undo writes the phone's snapshot back through this.
        callTimeLimit = callTimeLimit?.sanitized(),
        lockScreenCall = lockScreenCall?.toSettings()?.toBackup(),
        messengerCallsOff =
            messengerCallsOff
                ?.map { it.trim() }
                ?.filter { it in MessengerCalls.packageNames }
                ?.distinct()
                ?.sorted(),
        // Decoding drops a bad line and keeps the newest entries up to the cap.
        messengerCallDefaults =
            messengerCallDefaults?.let { lines ->
                MessengerCallDefaults.decode(lines.joinToString("\n")).map { (number, packageName) -> "$number=$packageName" }
            },
    )

private fun BackupRestore.BackupLockScreenCall.toSettings() = LockScreenCallSettings(enabled, LockScreenCallSettings.decode(people.joinToString("\n")))

private fun LockScreenCallSettings.toBackup() = BackupRestore.BackupLockScreenCall(enabled, LockScreenCallSettings.encode(people).lines().filter { it.isNotEmpty() })

private fun BackupCallTimeLimit.sanitized(): BackupCallTimeLimit {
    val person = CallTimeLimitPolicy.trustedPerson(trustedPersonName, trustedPersonNumber)
    return copy(
        minutes = CallTimeLimitPolicy.clampMinutes(minutes),
        scope = CallTimeLimitPolicy.Scope.fromStorageKey(scope).storageKey,
        trustedPersonName = person?.name.orEmpty(),
        trustedPersonNumber = person?.number.orEmpty(),
        ringTimeoutSeconds = ringTimeoutSeconds?.let(CallTimeLimitPolicy::clampRingTimeoutSeconds),
    )
}

private fun MutablePreferences.putOrRemoveStringSet(
    key: androidx.datastore.preferences.core.Preferences.Key<Set<String>>,
    values: Collection<String>,
) {
    if (values.isEmpty()) remove(key) else this[key] = values.toSet()
}

@Suppress("LongMethod")
internal fun BackupSettings.writeTo(preferences: MutablePreferences) {
    preferences[SpamRepository.KEY_BLOCK_CALLS] = blockCallsEnabled
    preferences[SpamRepository.KEY_BLOCK_SMS] = blockSmsEnabled
    preferences[SpamRepository.KEY_BLOCK_UNKNOWN] = blockUnknownEnabled
    preferences[SpamRepository.KEY_STIR_SHAKEN] = stirShakenEnabled
    if (stirTrustedAllowEnabled == null || (stirTrustedAllowEnabled && !stirTrustedAllowChosen)) {
        preferences.remove(SpamRepository.KEY_STIR_TRUSTED_ALLOW)
    } else {
        preferences[SpamRepository.KEY_STIR_TRUSTED_ALLOW] = stirTrustedAllowEnabled
    }
    preferences[SpamRepository.KEY_CONTACT_VERIFY_WARNING] = contactVerifyWarningEnabled
    preferences[SpamRepository.KEY_AUTOMUTE_LOW_CONFIDENCE] = autoMuteLowConfidenceEnabled
    preferences[SpamRepository.KEY_NEIGHBOR_SPOOF] = neighborSpoofEnabled
    preferences[SpamRepository.KEY_HEURISTICS] = heuristicsEnabled
    preferences[SpamRepository.KEY_SMS_CONTENT] = smsContentEnabled
    preferences[SpamRepository.KEY_SMS_BURST] = smsBurstEnabled
    preferences[SpamRepository.KEY_URL_STRIP_QUERY] = urlhausStripQueryEnabled
    preferences[SpamRepository.KEY_REMOTE_URL_LOOKUP] = urlhausRemoteLookupEnabled
    preferences[SpamRepository.KEY_LIVE_CALLER_ENRICHMENT] = liveCallerEnrichmentEnabled
    preferences[SpamRepository.KEY_PHONEBLOCK_LOOKUP] = phoneBlockLookupEnabled
    preferences[SpamRepository.KEY_CONTACT_WHITELIST] = contactWhitelistEnabled
    preferences[SpamRepository.KEY_CONTACTS_ONLY] = contactsOnlyEnabled
    preferences[SpamRepository.KEY_OUTGOING_RISK_WARNING] = outgoingRiskWarningEnabled
    preferences[SpamRepository.KEY_DB_PREFIX_EXPANSION] = dbPrefixExpansionEnabled
    preferences[SpamRepository.KEY_DB_PREFIX_MIN_MATCHES] = dbPrefixMinMatches
    preferences[SpamRepository.KEY_AGGRESSIVE_MODE] = aggressiveModeEnabled
    preferences[SpamRepository.KEY_ANSWERED_CALLER_TRUST] = answeredCallerTrustEnabled
    preferences[SpamRepository.KEY_ANSWERED_CALLER_THRESHOLD] = answeredCallerThreshold
    preferences[SpamRepository.KEY_ANSWERED_CALLER_WINDOW_DAYS] = answeredCallerWindowDays
    preferences[SpamRepository.KEY_EMERGENCY_CALLBACK_GRACE] = emergencyCallbackGraceEnabled
    preferences[SpamRepository.KEY_EMERGENCY_CALLBACK_WINDOW_MINUTES] = emergencyCallbackWindowMinutes
    preferences[SpamRepository.KEY_TIME_BLOCK] = timeBlockEnabled
    preferences[SpamRepository.KEY_TIME_BLOCK_START] = timeBlockStartHour
    preferences[SpamRepository.KEY_TIME_BLOCK_END] = timeBlockEndHour
    preferences[SpamRepository.KEY_FREQ_ESCALATION] = frequencyEscalationEnabled
    preferences[SpamRepository.KEY_FREQ_THRESHOLD] = frequencyThreshold
    preferences[SpamRepository.KEY_AUTO_CLEANUP] = autoCleanupEnabled
    preferences[SpamRepository.KEY_CLEANUP_DAYS] = cleanupDays
    preferences[SpamRepository.KEY_ML_SCORER] = mlScorerEnabled
    preferences[SpamRepository.KEY_RCS_FILTER] = rcsFilterEnabled
    preferences[SpamRepository.KEY_POST_CALL_SCREEN] = postCallScreenEnabled
    preferences[SpamRepository.KEY_SILENT_VOICEMAIL] = silentVoicemailEnabled
    preferences[SpamRepository.KEY_ANSWER_HANG_UP] = answerHangUpEnabled
    preferences[SpamRepository.KEY_HANG_UP_DELAY_SECONDS] = hangUpDelaySeconds
    preferences[SpamRepository.KEY_HARD_BLOCK_STYLE] = hardBlockStyle
    preferences[SpamRepository.KEY_PUSH_ALERT] = pushAlertEnabled
    preferences.putOrRemoveStringSet(SpamRepository.KEY_PUSH_ALERT_DISABLED, pushAlertDisabledPackages)
    preferences.putOrRemoveStringSet(SpamRepository.KEY_ALLOWED_REGIONS, allowedRegions)
    preferences[SpamRepository.KEY_REGION_BLOCK] = regionBlockEnabled && allowedRegions.isNotEmpty()
    RegulatoryPrefix.entries.forEach {
        when {
            it.key.name in enabledRegulatoryPrefixes -> preferences[it.key] = true
            !it.onByDefaultAtHome || it.key.name in disabledRegulatoryPrefixes -> preferences[it.key] = false
            else -> preferences.remove(it.key)
        }
    }
    preferences[SpamRepository.KEY_MEETING_MODE] = meetingModeEnabled
    meetingModeCalendarEnabled?.let { preferences[SpamRepository.KEY_MEETING_MODE_CALENDAR] = it }
    preferences.putOrRemoveStringSet(SpamRepository.KEY_MEETING_MODE_APPS, meetingModeApps)
    preferences.putOrRemoveStringSet(SpamRepository.KEY_CNAP_BLOCK_PATTERNS, cnapBlockPatterns)
    preferences.putOrRemoveStringSet(SpamRepository.KEY_CATEGORY_CALL_ACTIONS, categoryCallActions)
    preferences.putOrRemoveStringSet(SpamRepository.KEY_SELECTED_CONTACT_GROUPS, selectedContactGroups)
    if (activeProfileName == null) {
        preferences.remove(SpamRepository.KEY_ACTIVE_PROFILE)
    } else {
        preferences[SpamRepository.KEY_ACTIVE_PROFILE] = activeProfileName
    }
    outgoingCallHoldEnabled?.let { preferences[SpamRepository.KEY_OUTGOING_CALL_HOLD] = it }
    blockInternationalEnabled?.let { preferences[SpamRepository.KEY_BLOCK_INTERNATIONAL] = it }
    internationalAllowed?.let { preferences.putOrRemoveStringSet(SpamRepository.KEY_INTERNATIONAL_ALLOWED, it) }
    appTheme?.let { preferences[SpamRepository.KEY_APP_THEME] = it }
    strictOfflineEnabled?.let { preferences[SpamRepository.KEY_STRICT_OFFLINE] = it }
    when (appUpdateChecksEnabled) {
        true -> preferences[SpamRepository.KEY_APP_UPDATE_CHECKS] = true
        false -> preferences.remove(SpamRepository.KEY_APP_UPDATE_CHECKS)
        null -> Unit
    }
    when (feedMirrorUrl) {
        null -> Unit
        "" -> preferences.remove(SpamRepository.KEY_FEED_MIRROR_URL)
        else -> preferences[SpamRepository.KEY_FEED_MIRROR_URL] = feedMirrorUrl
    }
    if (notificationScreeningPackages == null) {
        // Backup was taken with the follow-the-defaults sentinel (or is a
        // pre-v7 backup without the field): restore that state rather
        // than leaving whatever customization the device currently has.
        preferences.remove(SpamRepository.KEY_NOTIFICATION_SCREENING_PACKAGES)
    } else {
        preferences[SpamRepository.KEY_NOTIFICATION_SCREENING_PACKAGES] =
            notificationScreeningPackages.toSet()
    }
    externalBlocklists?.let { lists -> writeExternalBlocklists(preferences, lists) }
    callTimeLimit?.let { limit ->
        preferences[SpamRepository.KEY_CALL_TIME_LIMIT] = limit.enabled
        preferences[SpamRepository.KEY_CALL_TIME_LIMIT_MINUTES] = limit.minutes
        preferences[SpamRepository.KEY_CALL_TIME_LIMIT_SCOPE] = limit.scope
        preferences[SpamRepository.KEY_CALL_TIME_LIMIT_STRICT_UNKNOWN] = limit.strictUnknown
        limit.ringTimeout?.let { preferences[SpamRepository.KEY_OUTGOING_RING_TIMEOUT] = it }
        limit.ringTimeoutSeconds?.let { preferences[SpamRepository.KEY_OUTGOING_RING_TIMEOUT_SECONDS] = CallTimeLimitPolicy.clampRingTimeoutSeconds(it) }
        if (limit.trustedPersonNumber.isBlank()) {
            preferences.remove(SpamRepository.KEY_TRUSTED_PERSON_NAME)
            preferences.remove(SpamRepository.KEY_TRUSTED_PERSON_NUMBER)
        } else {
            preferences[SpamRepository.KEY_TRUSTED_PERSON_NAME] = limit.trustedPersonName
            preferences[SpamRepository.KEY_TRUSTED_PERSON_NUMBER] = limit.trustedPersonNumber
        }
    }
    // The user's own attention sounds and reminder recording aren't in the file, so the ones on this phone stay.
    seniorCare?.toSettings()?.let { restored ->
        val here = SeniorCareSettings.from(preferences)
        restored.copy(ownSounds = here.ownSounds, reminderRecording = here.reminderRecording).writeTo(preferences)
    }
    lockScreenCall?.toSettings()?.writeTo(preferences)
    messengerCallsOff?.let { preferences.putOrRemoveStringSet(SpamRepository.KEY_MESSENGER_CALLS_OFF, it) }
    messengerCallDefaults?.let { lines ->
        if (lines.isEmpty()) {
            preferences.remove(SpamRepository.KEY_MESSENGER_CALL_DEFAULTS)
        } else {
            preferences[SpamRepository.KEY_MESSENGER_CALL_DEFAULTS] = lines.joinToString("\n")
        }
    }
    twoGCallNoticeEnabled?.let { preferences[SpamRepository.KEY_TWO_G_CALL_NOTICE] = it }
    emergencyAlertStatusEnabled?.let { preferences[SpamRepository.KEY_EMERGENCY_ALERT_STATUS] = it }
    hideCodesDuringCallsEnabled?.let { preferences[SpamRepository.KEY_HIDE_CODES_DURING_CALLS] = it }
    remoteControlAppWarningEnabled?.let { preferences[SpamRepository.KEY_REMOTE_CONTROL_APP_WARNING] = it }
}

/**
 * Makes [lists] the phone's whole set of subscribed lists. A list it already
 * has stays exactly as it is, fetch state and switch included: turning a list
 * on downloads it and turning it off deletes its numbers, which only the
 * repository does. A new one starts unfetched, so the next refresh downloads
 * it. A list left out is dropped (see droppedExternalBlocklistSources).
 */
private fun writeExternalBlocklists(
    preferences: MutablePreferences,
    lists: List<BackupExternalBlocklist>,
) {
    val current = preferences.externalBlocklistSubscriptions().associateBy { it.backupKey }
    val next =
        lists.map { list ->
            current[list.key] ?: if (list.url.isBlank()) {
                // Its labels go in with the restore's database rows.
                val labels = list.labels.orEmpty()
                ExternalBlocklistSubscription(
                    id = list.id,
                    label = list.label,
                    url = "",
                    enabled = true,
                    lastNumberCount = labels.count { CallerLabelCategory.blocks(it.category) },
                    kind = ExternalBlocklistSubscription.KIND_LABELS,
                    format = list.format,
                    lastLabelCount = labels.size,
                )
            } else {
                ExternalBlocklistSubscription(
                    id = ExternalBlocklistParser.idForUrl(list.url),
                    label = list.label,
                    url = list.url,
                    enabled = list.enabled,
                    numberPlan = list.numberPlan,
                    catalogId = list.catalogId,
                    kind = list.kind,
                    format = list.format,
                    minReports = list.minReports,
                )
            }
        }
    if (next.isEmpty()) {
        preferences.remove(SpamRepository.KEY_EXTERNAL_BLOCKLIST_SUBSCRIPTIONS)
    } else {
        preferences[SpamRepository.KEY_EXTERNAL_BLOCKLIST_SUBSCRIPTIONS] =
            externalBlocklistsAdapter.toJson(next.sortedBy { it.label.lowercase() })
    }
}
