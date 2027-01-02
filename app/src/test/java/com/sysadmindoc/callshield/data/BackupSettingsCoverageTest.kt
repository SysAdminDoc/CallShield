package com.sysadmindoc.callshield.data

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.sysadmindoc.callshield.data.BackupRestore.BackupSettings
import com.sysadmindoc.callshield.data.model.ListNumberPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * Every DataStore key SpamRepository declares is either carried by a backup or
 * left out on purpose, with the reason here. The outgoing-call hold, the feed
 * mirror, the theme and the update check were once missing and nothing noticed.
 */
class BackupSettingsCoverageTest {
    private val excluded =
        mapOf(
            "KEY_ABSTRACT_API_KEY" to "a retired API key the app deletes on start",
            "KEY_BLOCKLIST_SORT" to "how this phone's Rules list is sorted, a view choice and not protection",
            "KEY_APP_UPDATE_CHECKED_AT" to "the last update check's result, not a setting",
            "KEY_APP_UPDATE_CHECKSUM_URL" to "the last update check's result, not a setting",
            "KEY_APP_UPDATE_RELEASE_URL" to "the last update check's result, not a setting",
            "KEY_APP_UPDATE_STATUS" to "the last update check's result, not a setting",
            "KEY_APP_UPDATE_TAG" to "the last update check's result, not a setting",
            "KEY_COMMUNITY_REPORT_LEDGER" to "this phone's report outbox; restoring it would resend or drop reports",
            "KEY_COMMUNITY_REPORT_HISTORY" to "My reports, this phone's record of what it sent, kept no-backup like the outbox",
            "KEY_DB_UPDATED" to "sync state of this phone's copy of the database",
            "KEY_EXPECTING_CALL_UNTIL" to "a window of a few hours that a restore days later would find long over",
            "KEY_DB_VERSION" to "sync state of this phone's copy of the database",
            "KEY_DISMISSED_RULE_CONFLICTS" to "notices this phone already showed",
            "KEY_EVIDENCE_EXPIRY_RULE_APPLIED" to "a one-time fix to this phone's copy of the database",
            "KEY_TRUSTED_TEXT_ENCRYPTED" to
                "a one-time fix to this phone's copy of the database; the key that sealed the names never leaves the phone",
            "KEY_FEED_TRUST_FAILED_AT" to "sync state of this phone's feeds",
            "KEY_FEED_TRUST_FAILED_VERSION" to "sync state of this phone's feeds",
            "KEY_FEED_TRUST_NOTICE_VERSION" to "a notice this phone already showed",
            "KEY_HOT_DATA_CLEARED" to "sync state of this phone's trending feeds",
            "KEY_HOT_DATA_DIGESTS" to "sync state of this phone's trending feeds",
            "KEY_HOT_DATA_GENERATED_AT" to "sync state of this phone's trending feeds",
            "KEY_HOT_DATA_LAST_GOOD" to "sync state of this phone's trending feeds",
            "KEY_HOT_DATA_REFUSED" to "sync state of this phone's trending feeds",
            "KEY_HOT_DATA_UNAVAILABLE" to "sync state of this phone's trending feeds",
            "KEY_HOT_DATA_UNREACHABLE" to "sync state of this phone's trending feeds",
            "KEY_LAST_MANIFEST_DIGEST" to "sync state of this phone's copy of the database",
            "KEY_LAST_SHA" to "sync state of this phone's copy of the database",
            "KEY_LAST_SHARD_HASHES" to "sync state of this phone's copy of the database",
            "KEY_LAST_SYNC" to "sync state of this phone's copy of the database",
            "KEY_LAST_SYNC_SOURCE" to "sync state of this phone's copy of the database",
            "KEY_NOTIFICATION_CAPABILITY_API" to "a measurement of this phone",
            "KEY_NOTIFICATION_CAPABILITY_LATENCY" to "a measurement of this phone",
            "KEY_NOTIFICATION_CAPABILITY_OBSERVED_AT" to "a measurement of this phone",
            "KEY_NOTIFICATION_CAPABILITY_STATE" to "a measurement of this phone",
            "KEY_ONBOARDING_DONE" to "this install's setup progress",
            "KEY_PROTECTION_ROLE_EVER_HELD" to "this install's role history",
            "KEY_SETTINGS_PIN" to "the Settings PIN's salted hash, kept in the private no-backup store so a restore can't carry or clear it",
            "KEY_SETTINGS_PIN_FAILURES" to "wrong-PIN throttling on this phone",
            "KEY_SETTINGS_PIN_LOCKED_UNTIL" to "wrong-PIN throttling on this phone",
            "KEY_PROTECTION_ROLE_LOSS_NOTICE_SHOWN" to "a notice this phone already showed",
            "KEY_LISTENER_LOSS_NOTICE_SHOWN" to "a notice this phone already showed",
            "KEY_LOCK_SCREEN_CALL_NOTICE_SHOWN" to "a notice this phone already showed",
            "KEY_LISTENER_ACCESS_EVER_GRANTED" to "this install's access history",
            "KEY_SMS_CAPABILITY_API" to "a measurement of this phone",
            "KEY_SMS_CAPABILITY_LATENCY" to "a measurement of this phone",
            "KEY_SMS_CAPABILITY_OBSERVED_AT" to "a measurement of this phone",
            "KEY_SMS_CAPABILITY_STATE" to "a measurement of this phone",
            "KEY_THEME_DEFAULT_SETTLED" to "the theme migration's record; the theme itself is backed up",
            "KEY_TRENDING_APPLIED_AT" to "sync state of this phone's trending feeds",
            "KEY_RELEASE_NOTICE_CODE" to "the last release notice this phone downloaded, not a setting",
            "KEY_RELEASE_NOTICE_NAME" to "the last release notice this phone downloaded, not a setting",
            "KEY_RELEASE_NOTICE_URL" to "the last release notice this phone downloaded, not a setting",
            "KEY_RELEASE_NOTICE_SHA256" to "the last release notice this phone downloaded, not a setting",
            "KEY_RELEASE_NOTICE_DISMISSED" to "a notice this phone already showed",
            "KEY_LIST_CATALOG" to "the last list catalog this phone downloaded, not a setting",
            "KEY_TRENDING_NUMBERS" to "sync state of this phone's trending feeds",
            "KEY_SENIOR_OWN_SOUNDS" to "sound files copied into this phone's storage, which the backup file doesn't hold",
            "KEY_SENIOR_REMINDER_RECORDING" to "a recording copied into this phone's storage, which the backup file doesn't hold",
        )

    /** SpamRepository's DataStore keys by their Kotlin names. */
    private fun declaredKeys(): Map<String, Preferences.Key<*>> =
        SpamRepository::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && Preferences.Key::class.java.isAssignableFrom(it.type) }
            .associate { field ->
                field.isAccessible = true
                field.name to field.get(null) as Preferences.Key<*>
            }

    /** The keys a backup writes when every setting has a value. */
    private fun keysABackupWrites(): Set<Preferences.Key<*>> {
        val preferences = mutablePreferencesOf()
        BackupSettings(
            pushAlertDisabledPackages = listOf("com.example.chat"),
            regionBlockEnabled = true,
            allowedRegions = listOf("NY"),
            cnapBlockPatterns = listOf("SURVEY"),
            categoryCallActions = listOf("robocall=block"),
            selectedContactGroups = listOf("group:1"),
            activeProfileName = "recommended",
            notificationScreeningPackages = listOf("com.google.android.apps.messaging"),
            // A series that's on by default at home is only written once someone has set it.
            disabledRegulatoryPrefixes = RegulatoryPrefix.entries.filter { it.onByDefaultAtHome }.map { it.key.name },
            meetingModeApps = listOf("us.zoom.videomeetings"),
            meetingModeCalendarEnabled = true,
            outgoingCallHoldEnabled = true,
            blockInternationalEnabled = true,
            internationalAllowed = listOf("+44"),
            appTheme = "light",
            strictOfflineEnabled = true,
            appUpdateChecksEnabled = true,
            feedMirrorUrl = "https://mirror.example/callshield/",
            externalBlocklists = listOf(BackupRestore.BackupExternalBlocklist("https://lists.example/spam.txt", "Example")),
            callTimeLimit = BackupRestore.BackupCallTimeLimit(true, 30, "all_calls", "Ann", "+15551234567", strictUnknown = true, ringTimeout = true, ringTimeoutSeconds = 40),
            seniorCare = BackupRestore.BackupSeniorCare(),
            messengerCallsOff = listOf("ru.oneme.app"),
            messengerCallDefaults = listOf("+12125550101=com.whatsapp"),
            twoGCallNoticeEnabled = true,
            emergencyAlertStatusEnabled = true,
            hideCodesDuringCallsEnabled = true,
            remoteControlAppWarningEnabled = true,
            lockScreenCall = BackupRestore.BackupLockScreenCall(true, listOf("+15551234567=Ann")),
            stirTrustedAllowEnabled = false,
        ).writeTo(preferences)
        return preferences.asMap().keys
    }

    @Test
    fun `every settings key is backed up or left out with a reason`() {
        val keys = declaredKeys()
        assertTrue("found only ${keys.size} keys; the reflection broke", keys.size >= 90)
        val written = keysABackupWrites()

        val neither = keys.filter { (name, key) -> key !in written && name !in excluded }.keys.sorted()
        assertEquals("keys neither backed up nor excluded", emptyList<String>(), neither)
        val both = keys.filter { (name, key) -> key in written && name in excluded }.keys.sorted()
        assertEquals("keys backed up but still listed as excluded", emptyList<String>(), both)
        assertEquals("exclusions for keys that no longer exist", emptySet<String>(), excluded.keys - keys.keys)
        assertTrue(excluded.values.all { it.isNotBlank() })
    }

    @Test
    fun `every backed-up setting is read back, not just written`() {
        // A key writeTo writes but toBackupSettings doesn't read would come back
        // from a restore as its default, and the coverage check above can't see it.
        val custom =
            BackupSettings(
                blockCallsEnabled = false,
                blockSmsEnabled = false,
                blockUnknownEnabled = true,
                stirShakenEnabled = false,
                stirTrustedAllowEnabled = false,
                stirTrustedAllowChosen = true,
                contactVerifyWarningEnabled = false,
                autoMuteLowConfidenceEnabled = true,
                neighborSpoofEnabled = false,
                heuristicsEnabled = false,
                smsContentEnabled = false,
                smsBurstEnabled = false,
                urlhausStripQueryEnabled = false,
                urlhausRemoteLookupEnabled = true,
                liveCallerEnrichmentEnabled = true,
                phoneBlockLookupEnabled = true,
                contactWhitelistEnabled = false,
                contactsOnlyEnabled = true,
                dbPrefixExpansionEnabled = true,
                dbPrefixMinMatches = 3,
                aggressiveModeEnabled = true,
                answeredCallerTrustEnabled = false,
                answeredCallerThreshold = 5,
                answeredCallerWindowDays = 60,
                emergencyCallbackGraceEnabled = false,
                emergencyCallbackWindowMinutes = 90,
                timeBlockEnabled = true,
                timeBlockStartHour = 21,
                timeBlockEndHour = 6,
                frequencyEscalationEnabled = false,
                frequencyThreshold = 5,
                autoCleanupEnabled = true,
                cleanupDays = 14,
                mlScorerEnabled = false,
                rcsFilterEnabled = false,
                postCallScreenEnabled = true,
                silentVoicemailEnabled = true,
                answerHangUpEnabled = true,
                hangUpDelaySeconds = 4,
                hardBlockStyle = "quiet",
                pushAlertEnabled = false,
                pushAlertDisabledPackages = listOf("com.example.chat"),
                regionBlockEnabled = true,
                allowedRegions = listOf("NY"),
                cnapBlockPatterns = listOf("SURVEY"),
                categoryCallActions = CategoryCallPolicy.encode(mapOf(CallCategory.DebtCollector to CategoryCallAction.ALLOW)).toList(),
                selectedContactGroups = ContactGroupCatalog.preserveScope(listOf("group:1")).toList(),
                outgoingRiskWarningEnabled = true,
                activeProfileName = "strict",
                notificationScreeningPackages = listOf("com.google.android.apps.messaging"),
                enabledRegulatoryPrefixes = RegulatoryPrefix.entries.map { it.key.name },
                meetingModeEnabled = true,
                meetingModeApps = listOf("us.zoom.videomeetings"),
                meetingModeCalendarEnabled = true,
                outgoingCallHoldEnabled = true,
                blockInternationalEnabled = true,
                internationalAllowed = listOf("+1876", "+44"),
                appTheme = "light",
                strictOfflineEnabled = true,
                appUpdateChecksEnabled = true,
                feedMirrorUrl = "https://mirror.example/callshield/",
                externalBlocklists =
                    listOf(
                        BackupRestore.BackupExternalBlocklist(
                            url = "https://lists.example/co.json",
                            label = "Colombia",
                            enabled = false,
                            numberPlan = ListNumberPlan("CO", "57", "0", listOf(10)),
                            catalogId = "example-co",
                        ),
                    ),
                callTimeLimit = BackupRestore.BackupCallTimeLimit(true, 30, "all_calls", "Ann", "+15551234567", strictUnknown = true, ringTimeout = true, ringTimeoutSeconds = 40),
                seniorCare =
                    BackupRestore.BackupSeniorCare(
                        enabled = true,
                        ringerFloor = true,
                        ringerFloorPercent = 80,
                        escalatingRing = true,
                        escalateAfterSeconds = 20,
                        missedCallReminders = true,
                        reminderMinutes = 5,
                        spokenReminder = true,
                        flashAlerts = true,
                        speakCaller = true,
                        strongVibration = true,
                        hideBlockButtons = true,
                        speakerOnAnswer = true,
                        callVolumeFloor = true,
                        callVolumePercent = 90,
                        pulseScreen = true,
                        attentionSound = true,
                        attentionSounds = listOf("horn", "sonar"),
                        attentionRotation = "week",
                        attentionSince = 20_000,
                        varyReminders = true,
                        reminderCard = true,
                        recentsEndReminders = true,
                        vibrationPattern = "sos",
                        soundGainDb = -4,
                        soundShape = "walls",
                        softerAtNight = true,
                        nightStartMinutes = 1_290,
                        nightEndMinutes = 390,
                        nightCapPercent = 30,
                        nightTrustedExempt = false,
                    ),
                messengerCallsOff = listOf("org.telegram.messenger", "ru.oneme.app"),
                messengerCallDefaults = listOf("+12125550101=com.whatsapp", "+12125550102=ru.oneme.app"),
                twoGCallNoticeEnabled = true,
                emergencyAlertStatusEnabled = true,
                hideCodesDuringCallsEnabled = true,
                remoteControlAppWarningEnabled = false,
                lockScreenCall = BackupRestore.BackupLockScreenCall(true, listOf("+15551234567=Ann", "5559876543=Ben")),
            )
        val written = mutablePreferencesOf().also { custom.sanitized().writeTo(it) }
        val restored = mutablePreferencesOf().also { written.toBackupSettings().sanitized().writeTo(it) }

        assertEquals(written.asMap(), restored.asMap())
        // Each value differs from a phone on its defaults, so the round trip proves something.
        val defaults =
            mutablePreferencesOf().also {
                BackupSettings(outgoingCallHoldEnabled = false, appTheme = "amoled", appUpdateChecksEnabled = false, feedMirrorUrl = "")
                    .sanitized()
                    .writeTo(it)
            }
        val unchanged =
            written
                .asMap()
                .filter { (key, value) -> defaults.asMap()[key] == value }
                .keys
                .map { it.name }
        assertEquals(emptyList<String>(), unchanged)
    }

    @Test
    fun `the settings that were missing round-trip`() {
        val source =
            mutablePreferencesOf(
                SpamRepository.KEY_OUTGOING_CALL_HOLD to true,
                SpamRepository.KEY_APP_THEME to "light",
                SpamRepository.KEY_APP_UPDATE_CHECKS to true,
                SpamRepository.KEY_FEED_MIRROR_URL to "https://mirror.example/callshield/",
            )
        val restored = mutablePreferencesOf()

        source.toBackupSettings().sanitized().writeTo(restored)

        assertEquals(true, restored[SpamRepository.KEY_OUTGOING_CALL_HOLD])
        assertEquals("light", restored[SpamRepository.KEY_APP_THEME])
        assertEquals(true, restored[SpamRepository.KEY_APP_UPDATE_CHECKS])
        assertEquals("https://mirror.example/callshield/", restored[SpamRepository.KEY_FEED_MIRROR_URL])
    }

    @Test
    fun `a phone without a mirror or update checks restores without them`() {
        val restored =
            mutablePreferencesOf(
                SpamRepository.KEY_APP_UPDATE_CHECKS to true,
                SpamRepository.KEY_FEED_MIRROR_URL to "https://old.example/",
            )

        mutablePreferencesOf().toBackupSettings().sanitized().writeTo(restored)

        assertEquals(null, restored[SpamRepository.KEY_APP_UPDATE_CHECKS])
        assertEquals(null, restored[SpamRepository.KEY_FEED_MIRROR_URL])
        assertEquals("amoled", restored[SpamRepository.KEY_APP_THEME])
    }

    /** Brazil's default is off, and a backup from before that existed says on for everyone who never touched it. */
    @Test
    fun `an older backup's verified caller switch counts only when it was turned off`() {
        fun restored(settings: BackupSettings) = mutablePreferencesOf().also { settings.sanitized().writeTo(it) }[SpamRepository.KEY_STIR_TRUSTED_ALLOW]

        assertEquals(null, restored(BackupSettings(stirTrustedAllowEnabled = true)))
        assertEquals(false, restored(BackupSettings(stirTrustedAllowEnabled = false)))
        assertEquals(true, restored(mutablePreferencesOf(SpamRepository.KEY_STIR_TRUSTED_ALLOW to true).toBackupSettings()))
    }

    @Test
    fun `an older backup without these settings leaves them alone`() {
        val current =
            mutablePreferencesOf(
                SpamRepository.KEY_OUTGOING_CALL_HOLD to true,
                SpamRepository.KEY_APP_THEME to "graphite",
                SpamRepository.KEY_FEED_MIRROR_URL to "https://mirror.example/",
                SpamRepository.KEY_SENIOR_CARE to true,
                SpamRepository.KEY_SENIOR_REMINDER_MINUTES to 5,
            )

        BackupSettings().sanitized().writeTo(current)

        assertEquals(true, current[SpamRepository.KEY_OUTGOING_CALL_HOLD])
        assertEquals("graphite", current[SpamRepository.KEY_APP_THEME])
        assertEquals("https://mirror.example/", current[SpamRepository.KEY_FEED_MIRROR_URL])
        assertEquals(true, current[SpamRepository.KEY_SENIOR_CARE])
        assertEquals(5, current[SpamRepository.KEY_SENIOR_REMINDER_MINUTES])
    }

    /** #53: the files stay on the phone they were added on, so a restore has nothing to say about them. */
    @Test
    fun `a restore keeps the attention sounds added on this phone`() {
        val own = listOf(OwnSound("ring-a.mp3", "Doorbell"))
        val phone = mutablePreferencesOf().also { SeniorCareSettings(enabled = true, ownSounds = own).writeTo(it) }
        val backup =
            BackupSettings(seniorCare = BackupRestore.BackupSeniorCare(enabled = true, attentionSound = true, attentionSounds = listOf("horn")))

        backup.sanitized().writeTo(phone)

        val restored = SeniorCareSettings.from(phone)
        assertEquals(own, restored.ownSounds)
        assertEquals(setOf("horn"), restored.attentionSounds)
        assertTrue(restored.attentionSound)
    }

    /** #65 */
    @Test
    fun `a restore keeps the reminder recording added on this phone`() {
        val phone = mutablePreferencesOf().also { SeniorCareSettings(enabled = true, reminderRecording = "ring-a.m4a").writeTo(it) }
        val backup = BackupSettings(seniorCare = BackupRestore.BackupSeniorCare(enabled = true, missedCallReminders = true))

        backup.sanitized().writeTo(phone)

        assertEquals("ring-a.m4a", SeniorCareSettings.from(phone).reminderRecording)
        assertTrue(SeniorCareSettings.from(phone).missedCallReminders)
    }

    /** #80 */
    @Test
    fun `a backup from before the emergency contacts leaves this phone's alone, and a broken one is cleaned`() {
        val ann = CallTimeLimitPolicy.TrustedPerson("Ann", "+15551234567")
        val phone = mutablePreferencesOf().also { LockScreenCallSettings(enabled = true, people = listOf(ann)).writeTo(it) }

        BackupSettings().sanitized().writeTo(phone)
        assertEquals(LockScreenCallSettings(enabled = true, people = listOf(ann)), LockScreenCallSettings.from(phone))

        val broken = BackupRestore.BackupLockScreenCall(true, listOf("nothing", "=Nobody", "5559876543=Ben", "5550001111=Cy", "5552223333=Di"))
        BackupSettings(lockScreenCall = broken).sanitized().writeTo(phone)
        assertEquals(listOf("Ben", "Cy"), LockScreenCallSettings.from(phone).people.map { it.name })
    }

    @Test
    fun `a theme or mirror this version can't use is dropped`() {
        val sanitized = BackupSettings(appTheme = "neon", feedMirrorUrl = "http://mirror.example/").sanitized()

        assertEquals(null, sanitized.appTheme)
        assertEquals(null, sanitized.feedMirrorUrl)
    }
}
