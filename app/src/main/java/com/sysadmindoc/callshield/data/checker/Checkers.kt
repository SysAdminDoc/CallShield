package com.sysadmindoc.callshield.data.checker

import android.Manifest
import android.content.Context
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.datastore.preferences.core.Preferences
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallbackDetector
import com.sysadmindoc.callshield.data.CallerCountry
import com.sysadmindoc.callshield.data.CampaignDetector
import com.sysadmindoc.callshield.data.ContactGroupCatalog
import com.sysadmindoc.callshield.data.EmergencyNumberFloor
import com.sysadmindoc.callshield.data.ExpectingCall
import com.sysadmindoc.callshield.data.HashWildcardMatcher
import com.sysadmindoc.callshield.data.InternationalCalls
import com.sysadmindoc.callshield.data.NumberingPlan
import com.sysadmindoc.callshield.data.OfficialLines
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.data.RegionRules
import com.sysadmindoc.callshield.data.RegulatoryPrefix
import com.sysadmindoc.callshield.data.SmsContentAnalyzer
import com.sysadmindoc.callshield.data.SmsContextChecker
import com.sysadmindoc.callshield.data.SourceEvidenceCodec
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.SpamMLScorer
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.SystemBlockList
import com.sysadmindoc.callshield.data.abroadFromEvery
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.repository.DB_PREFIX_MIN_MATCHES_DEFAULT
import com.sysadmindoc.callshield.data.repository.SpamRepositoryImpl
import com.sysadmindoc.callshield.data.repository.coerceDbPrefixMinMatches
import com.sysadmindoc.callshield.domain.model.CallSuspicion
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.ui.describeIdentityEvidence
import com.sysadmindoc.callshield.ui.joinSignalLabels
import com.sysadmindoc.callshield.ui.signalLabel
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.Calendar

/** Absolute safety floor for recognized emergency and public-safety codes. */
internal class EmergencyNumberFloorChecker : IChecker {
    override val priority = CheckerPriority.EMERGENCY_FLOOR
    override val name = CheckerPriority.EMERGENCY_FLOOR_MATCH_SOURCE

    override suspend fun check(ctx: CheckContext): BlockResult? {
        if (ctx.smsBody != null || !EmergencyNumberFloor.isProtected(ctx.number)) return null
        return BlockResult.allow(
            matchSource = name,
            type = "safety_floor",
            description = ctx.appContext.getString(R.string.block_reason_emergency_floor),
        )
    }
}

/** Absolute safety floor for short, explicit verification-code messages. */
internal class VerificationMessageFloorChecker(
    private val smsContentAnalyzer: SmsContentAnalyzer,
) : IChecker {
    override val priority = CheckerPriority.OTP_FLOOR
    override val name = CheckerPriority.OTP_FLOOR_MATCH_SOURCE

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val body = ctx.smsBody ?: return null
        if (!smsContentAnalyzer.isVerificationMessage(body)) return null
        return BlockResult.allow(
            matchSource = name,
            type = "safety_floor",
            description = ctx.appContext.getString(R.string.block_reason_verification_floor),
        )
    }
}

// ─────────────────────────────────────────────────────────────────────
// Allow-side checkers
// ─────────────────────────────────────────────────────────────────────

/**
 * User-added whitelist — the highest-priority allow. Emergency-flagged
 * entries surface with `emergency_contact` matchSource so the block log
 * and detail screen can distinguish them. An entry for the exact number
 * comes before one that covers it as part of a number block.
 */
internal class WhitelistChecker(
    private val repo: SpamRepositoryImpl,
) : IChecker {
    override val priority = CheckerPriority.MANUAL_WHITELIST
    override val name = "manual_whitelist"

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val entry =
            ctx.lookupForms.firstNotNullOfOrNull { repo.findWhitelistEntryInternal(it) }
                ?: repo.findWhitelistRangeEntryInternal(ctx.lookupForms)
                ?: return null
        // The private name rides in the description, so the overlay can name
        // the caller without a second lookup inside the screening deadline.
        // It stays sealed here (no Keystore call before respondToCall); the
        // overlay service opens it once the call has been let through.
        // The reminder and photo ride along the same way, for the same popup.
        return BlockResult
            .allow(
                matchSource = if (entry.isEmergency) "emergency_contact" else "manual_whitelist",
                description = entry.name,
                ruleId = entry.id,
            ).copy(trustedReminder = entry.reminder, trustedPhoto = entry.photoFile)
    }
}

/**
 * Device contacts — if the caller is in the user's address book they are
 * never spam. Gated by the `contact_whitelist_enabled` setting because
 * some users sync thousands of contacts they don't actively trust.
 *
 * A number the user blocked themselves is the exception (#59): the contact
 * stands aside and [UserBlocklistChecker] blocks it. Downloaded rows, rules
 * and heuristics still yield to a contact.
 */
internal class ContactWhitelistChecker(
    private val appContext: Context,
    private val spamHeuristics: SpamHeuristics,
    private val contactLookup: (Context, String, Set<String>?) -> Boolean = spamHeuristics::isInContacts,
    private val hasOwnBlock: suspend (List<String>) -> Boolean = { false },
) : IChecker {
    override val priority = CheckerPriority.CONTACT_WHITELIST
    override val name = "contact_whitelist"

    override suspend fun isEnabled(ctx: CheckContext): Boolean = ctx.prefs[SpamRepository.KEY_CONTACT_WHITELIST] ?: true

    override suspend fun check(ctx: CheckContext): BlockResult? =
        if (
            !hasOwnBlock(ctx.lookupForms) &&
            contactLookup(
                appContext,
                ctx.number,
                ctx.prefs[SpamRepository.KEY_SELECTED_CONTACT_GROUPS]?.let(ContactGroupCatalog::preserveScope),
            )
        ) {
            BlockResult.allow("contact_whitelist")
        } else {
            null
        }
}

/**
 * Contacts-only mode — blocks all calls from numbers not in the device
 * address book. Gated by `KEY_CONTACTS_ONLY` (default OFF).
 *
 * Sits below CONTACT_WHITELIST (so contacts are allowed first) and above
 * STIR_SHAKEN and all explicit user rules. When active, only contacts
 * and manual-whitelist entries ring through.
 */
internal class ContactsOnlyChecker(
    private val appContext: Context,
    private val spamHeuristics: SpamHeuristics,
    private val contactsReadable: (Context) -> Boolean = {
        CallShieldPermissions.isPermissionGranted(it, Manifest.permission.READ_CONTACTS)
    },
    private val now: () -> Long = System::currentTimeMillis,
) : IChecker {
    override val priority = CheckerPriority.CONTACTS_ONLY
    override val name = "contacts_only"

    // Calls-only, per the documented contract — an SMS from a non-contact
    // (OTP shortcode, bank, delivery) must not be logged as a blocked call.
    // An "Expecting a call" window is for exactly the stranger this mode rejects.
    override suspend fun isEnabled(ctx: CheckContext): Boolean =
        ctx.smsBody == null &&
            (ctx.prefs[SpamRepository.KEY_CONTACTS_ONLY] ?: false) &&
            !ExpectingCall.isActive(ctx.prefs, now())

    override suspend fun check(ctx: CheckContext): BlockResult? {
        // Without READ_CONTACTS every lookup misses, so every caller, saved
        // contacts included, would read as a stranger and be rejected. The
        // documented contract (CallShieldPermissions) is no opinion while the
        // permission is missing: fail open.
        if (!contactsReadable(appContext)) return null
        return if (!spamHeuristics.isInContacts(appContext, ctx.number)) {
            BlockResult.block("contacts_only", description = appContext.getString(R.string.block_reason_contacts_only))
        } else {
            null
        }
    }
}

/**
 * STIR/SHAKEN attestation-level TRUST allow.
 *
 * Complementary to [StirShakenChecker] (which blocks on `VERIFICATION_STATUS_FAILED`).
 * When the carrier actively signs for the calling number
 * (`VERIFICATION_STATUS_PASSED`, attestation-level A or B in the SHAKEN
 * framework), treat that as a trust signal strong enough to short-circuit
 * the weaker downstream blockers — heuristic, ML, campaign-burst, frequency.
 *
 * Priority slot: [CheckerPriority.STIR_SHAKEN_TRUSTED] = 5_300. This sits
 * BELOW every explicit user rule (manual whitelist, contact whitelist,
 * user blocklist, prefix, wildcard, hash-wildcard, system-block-list) and
 * BELOW the STIR_SHAKEN block — a user who explicitly blocked a number
 * keeps that intent even if the carrier verifies it, and a carrier that
 * says "this specific call is spoofed" beats a generic "we trust this
 * caller's line identity." The allow still lands ABOVE heuristic / ML /
 * campaign-burst / frequency so it does what it's here to do.
 *
 * Rationale (from Round-2 research, aj3423/SpamBlocker + adamff-dev): US
 * wholesale carriers frequently attest "C" on legitimate traffic, so we
 * do NOT treat C as a sole block signal. We only fire the allow on a
 * positive PASSED signal, never on the absence of one.
 *
 * A PASSED attestation proves the caller owns the line, not that the call
 * is wanted: 44% to 51% of robocalls in 2024 carried A-level attestation.
 * The allow sits above the downloaded database to protect the real owners
 * of numbers that were spoofed in old complaint data, so it only overrides
 * a database row whose evidence is stale (see [hasCurrentEvidence]). A row
 * with current evidence falls through to [DatabaseChecker] and blocks. On an
 * organization's published line ([OfficialLines]) only community trending
 * counts as current, since complaints about it are spoofing of the real owner.
 *
 * Gated on the user setting and the runtime ability to read a
 * verification status (non-null); skipped for historical scans and SMS.
 */
internal class StirShakenTrustChecker(
    private val repo: SpamRepositoryImpl,
    private val wallClock: () -> Long = System::currentTimeMillis,
) : IChecker {
    override val priority = CheckerPriority.STIR_SHAKEN_TRUSTED
    override val name = "stir_shaken_trusted"

    override suspend fun isEnabled(ctx: CheckContext): Boolean =
        isEnabledPure(
            settingEnabled = ctx.prefs[SpamRepository.KEY_STIR_TRUSTED_ALLOW] ?: true,
            verificationStatus = ctx.verificationStatus,
        )

    override suspend fun check(ctx: CheckContext): BlockResult? {
        if (ctx.verificationStatus != VERIFICATION_STATUS_PASSED) return null
        val now = wallClock()
        val trending = ctx.lookupForms.any { isTrendingNow(ctx.prefs, it, now) }
        val entry = ctx.lookupForms.firstNotNullOfOrNull { repo.findByNumberInternal(it) }
        val officialLine = ctx.lookupForms.any { OfficialLines.organization(it) != null }
        return decidePure(ctx.verificationStatus, entry, trending = trending, officialLine = officialLine)
    }

    companion object {
        /**
         * Whether [number] was on a hot list applied within
         * [SpamRepository.HOT_ROW_TTL_MS] of [now]. A list that stopped arriving,
         * through an outage or a refused feed, stops counting when its rows would
         * have expired, and a set with no applied time doesn't count at all.
         */
        internal fun isTrendingNow(
            prefs: Preferences,
            number: String,
            now: Long,
        ): Boolean {
            val appliedAt = prefs[SpamRepository.KEY_TRENDING_APPLIED_AT] ?: return false
            return now - appliedAt <= SpamRepository.HOT_ROW_TTL_MS &&
                prefs[SpamRepository.KEY_TRENDING_NUMBERS]?.contains(number) == true
        }

        // android.telecom.Connection.VERIFICATION_STATUS_PASSED == 1 (AOSP).
        // Reproduced here as a plain Int so JVM unit tests can feed the
        // pure helpers without pulling in the android.telecom stub, which
        // throws `RuntimeException("Stub!")` for field reads on unit-test
        // classpath unless testOptions.unitTests.returnDefaultValues = true
        // (which we intentionally don't set — it masks real bugs).
        internal const val VERIFICATION_STATUS_PASSED = 1

        /** Pure-logic helper — testable without a CheckContext or Android. */
        internal fun isEnabledPure(
            settingEnabled: Boolean,
            verificationStatus: Int?,
        ): Boolean = settingEnabled && verificationStatus != null

        /** Database evidence at most this old outranks a PASSED attestation. */
        internal const val CURRENT_EVIDENCE_DAYS = 365L

        private const val HOT_LIST_SOURCE = "hot_list"
        private const val ISO_DATE_LENGTH = 10

        /**
         * Pure-logic helper. Allows iff the carrier signed PASSED and the
         * matching database row, if any, has no current evidence against it.
         * [trending] says the number is on the hot list right now, which a
         * database row can't show itself: the hot sync keeps the database
         * row and stores no hot row of its own for that number.
         * [officialLine] says the number is an organization's published line
         * ([OfficialLines]). Complaint data about those is spoofing of the
         * real owner, so only community trending keeps a row current.
         */
        internal fun decidePure(
            verificationStatus: Int?,
            row: SpamNumber? = null,
            today: LocalDate = LocalDate.now(ZoneOffset.UTC),
            trending: Boolean = false,
            officialLine: Boolean = false,
        ): BlockResult? =
            when {
                verificationStatus != VERIFICATION_STATUS_PASSED -> null
                row != null && (trending || isCurrent(row, today, officialLine)) -> null
                else -> BlockResult.allow("stir_shaken_trusted")
            }

        private fun isCurrent(
            row: SpamNumber,
            today: LocalDate,
            officialLine: Boolean,
        ): Boolean = if (officialLine) row.source == HOT_LIST_SOURCE else hasCurrentEvidence(row, today)

        /**
         * Whether a row is recent enough to block a caller the carrier
         * verified: seen within [CURRENT_EVIDENCE_DAYS], by its own date or
         * any evidence record's, or a hot-list row of its own. Community
         * reports count by their date like any other evidence. Their tier
         * can't stand in for a date, because a row's report count mixes
         * one community report into the old complaint count and so reads
         * as corroborated forever. A row with none of those is old
         * complaint data, where the real owners of spoofed numbers sit.
         */
        internal fun hasCurrentEvidence(
            row: SpamNumber,
            today: LocalDate,
        ): Boolean {
            if (row.source == HOT_LIST_SOURCE) return true
            val cutoff = today.minusDays(CURRENT_EVIDENCE_DAYS)
            if (seenSince(row.lastSeen, cutoff)) return true
            return SourceEvidenceCodec.decode(row.evidenceJson).any { seenSince(it.lastSeen, cutoff) }
        }

        /** An undated or unreadable stamp is no evidence of recency. */
        private fun seenSince(
            date: String,
            cutoff: LocalDate,
        ): Boolean =
            try {
                !LocalDate.parse(date.take(ISO_DATE_LENGTH)).isBefore(cutoff)
            } catch (_: DateTimeParseException) {
                false
            }
    }
}

/**
 * STIR/SHAKEN — carrier-signed attestation. On Android 11+ the telecom
 * stack exposes [android.telecom.Call.Details.callerNumberVerificationStatus];
 * `VERIFICATION_STATUS_FAILED` is a very strong spam signal (the carrier
 * actively believes the calling number is spoofed).
 *
 * Sits BELOW the manual-whitelist + contact-whitelist tier so users who
 * have explicitly trusted a number — emergency contacts on a legacy
 * PBX, a relative on an old VoIP trunk that hasn't deployed STIR — can
 * still ring through. Moved here from the screening service for exactly
 * this reason after a v1.6.0 code review.
 *
 * Paired with [StirShakenTrustChecker] which handles the PASSED case.
 *
 * Gated on both the user setting and the runtime ability to read a
 * verification status (non-null); skipped for historical scans and SMS.
 */
internal class StirShakenChecker : IChecker {
    override val priority = CheckerPriority.STIR_SHAKEN
    override val name = "stir_shaken_failed"
    override val isAutomatic = true

    override suspend fun isEnabled(ctx: CheckContext): Boolean = (ctx.prefs[SpamRepository.KEY_STIR_SHAKEN] ?: true) && ctx.verificationStatus != null

    override suspend fun check(ctx: CheckContext): BlockResult? {
        @Suppress("DEPRECATION")
        val failed = ctx.verificationStatus == android.telecom.Connection.VERIFICATION_STATUS_FAILED
        return if (failed) {
            BlockResult.block(
                matchSource = "stir_shaken_failed",
                type = "spoofed",
                description = ctx.appContext.getString(R.string.block_reason_carrier_unverified),
            )
        } else {
            null
        }
    }
}

// ─────────────────────────────────────────────────────────────────────
// Block-side: explicit user / DB / rule matches
// ─────────────────────────────────────────────────────────────────────

/**
 * Short-lived allow for one-off caller recovery. It lives below permanent
 * explicit blocks but above downloaded exact reputation rows.
 */
internal class TemporaryAllowChecker(
    private val repo: SpamRepositoryImpl,
) : IChecker {
    override val priority = CheckerPriority.TEMPORARY_ALLOW
    override val name = "temporary_allow"

    override suspend fun check(ctx: CheckContext): BlockResult? {
        ctx.lookupForms.firstNotNullOfOrNull { repo.findTemporaryWhitelistEntryInternal(it) } ?: return null
        return BlockResult.allow("temporary_allow")
    }
}

/**
 * "Expecting a call" window: an unknown caller rings until it ends. Every check
 * above it still applies (the user's blocklist, system list and wildcard rules,
 * a failed STIR/SHAKEN check), and texts aren't affected.
 */
internal class ExpectingCallChecker(
    private val now: () -> Long = System::currentTimeMillis,
) : IChecker {
    override val priority = CheckerPriority.EXPECTING_CALL
    override val name = "expecting_call"

    override suspend fun isEnabled(ctx: CheckContext): Boolean = ctx.smsBody == null && ExpectingCall.isActive(ctx.prefs, now())

    override suspend fun check(ctx: CheckContext): BlockResult = BlockResult.allow("expecting_call")
}

/**
 * Read-only view of Android's system-wide block list (A4). Allows
 * CallShield to respect blocks set by the stock Phone / Messages app
 * without maintaining a bidirectional mirror. Silently no-ops when the
 * app lacks the default-dialer role.
 */
internal class SystemBlockListChecker(
    private val appContext: Context,
) : IChecker {
    override val priority = CheckerPriority.SYSTEM_BLOCK_LIST
    override val name = "system_block_list"

    override suspend fun check(ctx: CheckContext): BlockResult? =
        if (SystemBlockList.isBlocked(appContext, ctx.number)) {
            BlockResult.block(
                matchSource = "system_block_list",
                type = "user_blocked",
                description = appContext.getString(R.string.block_reason_system_block_list),
            )
        } else {
            null
        }
}

/**
 * Combined user-blocklist + GitHub database lookup — both live in the
 * same `spam_numbers` table. A single Room query handles both.
 */
internal class UserBlocklistChecker(
    private val repo: SpamRepositoryImpl,
) : IChecker {
    override val priority = CheckerPriority.USER_BLOCKLIST
    override val name = "user_blocklist"

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val entry = ctx.lookupForms.firstNotNullOfOrNull { form -> repo.findByNumberInternal(form)?.takeIf { it.isUserBlocked } }
        return if (entry != null) {
            val source = if (entry.expiresAt == null) "user_blocklist" else "temporary_block"
            val description =
                if (entry.expiresAt == null) {
                    entry.description
                } else {
                    entry.description.ifBlank { ctx.appContext.getString(R.string.block_reason_temporary_block) }
                }
            BlockResult.block(source, entry.type, description, ruleId = entry.id)
        } else {
            null
        }
    }
}

internal class DatabaseChecker(
    private val repo: SpamRepositoryImpl,
) : IChecker {
    override val priority = CheckerPriority.GITHUB_DATABASE
    override val name = "database"
    override val isAutomatic = true

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val entry = ctx.lookupForms.firstNotNullOfOrNull { form -> repo.findByNumberInternal(form)?.takeUnless { it.isUserBlocked } }
        return if (entry != null) {
            // A live call from a published line the carrier didn't verify: say
            // whose number was faked, not the complaint fields the spoofing left
            // behind. A lookup, a text, a verified call or one whose status
            // Android didn't give keeps the stored text, since "didn't verify"
            // wouldn't be known true of it.
            val status = ctx.verificationStatus
            val unverifiedLiveCall =
                ctx.realtimeCall && ctx.smsBody == null && status != null && status != StirShakenTrustChecker.VERIFICATION_STATUS_PASSED
            val organization = ctx.lookupForms.firstNotNullOfOrNull { OfficialLines.organization(it) }?.takeIf { unverifiedLiveCall }
            val description =
                organization?.let { ctx.appContext.getString(R.string.block_reason_official_line_unverified, it) }
                    // The stored text, so a block saved from Lookup keeps it; screens format it.
                    ?: entry.description
            BlockResult.block("database", entry.type, description)
        } else {
            null
        }
    }
}

/**
 * Database prefix auto-expansion — when the exact number isn't in the DB
 * but another entry sharing the same prefix (minus last 2 digits) exists,
 * block with reduced confidence. Catches campaign number siblings.
 */
internal class DbPrefixExpansionChecker(
    private val repo: SpamRepositoryImpl,
) : IChecker {
    override val priority = CheckerPriority.DB_PREFIX_EXPANSION
    override val name = "db_prefix_expansion"
    override val isAutomatic = true

    override suspend fun isEnabled(ctx: CheckContext): Boolean = ctx.prefs[SpamRepository.KEY_DB_PREFIX_EXPANSION] ?: false

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val minimum = (ctx.prefs[SpamRepository.KEY_DB_PREFIX_MIN_MATCHES] ?: DB_PREFIX_MIN_MATCHES_DEFAULT).coerceDbPrefixMinMatches()
        val matched = repo.dbPrefixMatchCount(ctx.lookupForms)
        if (matched < minimum) return null
        return BlockResult.block(
            "db_prefix_expansion",
            description = ctx.appContext.resources.getQuantityString(R.plurals.block_reason_db_prefix_count, matched, matched),
            confidence = 50,
        )
    }
}

/**
 * NPA-NXX (or arbitrary digit-prefix) matcher. Prefixes are loaded once
 * and cached in [SpamRepositoryImpl]; cache invalidation happens on sync.
 */
internal class PrefixChecker(
    private val repo: SpamRepositoryImpl,
) : IChecker {
    override val priority = CheckerPriority.PREFIX_MATCH
    override val name = "prefix"
    override val isAutomatic = true

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val forms = ctx.lookupForms
        for (prefix in repo.getPrefixesCachedInternal()) {
            if (forms.any { it.startsWith(prefix.prefix) }) {
                return BlockResult.block("prefix", prefix.type, prefix.description)
            }
        }
        return null
    }
}

/** The phone's home region, which decides what a number in national form means. */
private val phoneHomeRegion: (Context) -> String? = { PhoneIdentityCanonicalizer.cachedFromContext(it).homeRegionIso }

/** The phone's home region and the countries of its other SIMs, for rules a regulator set for calls in its country. */
private fun homes(
    ctx: CheckContext,
    homeRegion: (Context) -> String?,
): List<String?> = listOf(homeRegion(ctx.appContext)) + ctx.otherSimRegions

/** Opt-in blocks for sales-call ranges a regulator set aside ([RegulatoryPrefix]). */
internal class RegulatoryPrefixChecker(
    private val homeRegion: (Context) -> String? = phoneHomeRegion,
) : IChecker {
    override val priority = CheckerPriority.REGULATORY_PREFIX
    override val name = "regulatory_prefix"

    override suspend fun isEnabled(ctx: CheckContext): Boolean = RegulatoryPrefix.entries.any { !it.allows && it.isOn(ctx.prefs) { homes(ctx, homeRegion) } }

    override suspend fun check(ctx: CheckContext): BlockResult? =
        RegulatoryPrefix.enabledMatch(ctx.prefs, ctx.number, allows = false) { homes(ctx, homeRegion) }?.let { range ->
            BlockResult.block(name, "telemarketer", ctx.appContext.getString(range.descriptionRes))
        }
}

/** Names the series behind a call no automatic layer may stop ([RegulatoryPrefix.ringsPastAutomatic]). */
internal class RegulatoryAllowChecker(
    private val homeRegion: (Context) -> String? = phoneHomeRegion,
) : IChecker {
    override val priority = CheckerPriority.REGULATORY_ALLOW
    override val name = "regulatory_allow"

    override suspend fun isEnabled(ctx: CheckContext): Boolean {
        val homes = homes(ctx, homeRegion)
        return RegulatoryPrefix.INDIA_140.regionIso in homes || RegulatoryPrefix.entries.any { it.allows && it.isOn(ctx.prefs) { homes } }
    }

    override suspend fun check(ctx: CheckContext): BlockResult? =
        RegulatoryPrefix
            .ringsPastAutomatic(ctx.prefs, ctx.number, isCall = ctx.smsBody == null) { homes(ctx, homeRegion) }
            ?.let { series -> BlockResult.allow(name, description = ctx.appContext.getString(series.descriptionRes)) }
}

/**
 * Wildcard / regex rules (Feature 8). Cached list; invalidated on edit.
 * A7 schedule gating: rules may carry a day/hour window that skips the
 * (potentially expensive) regex match when inactive.
 */
internal class WildcardChecker(
    private val repo: SpamRepositoryImpl,
) : IChecker {
    override val priority = CheckerPriority.WILDCARD_RULE
    override val name = "wildcard"

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val rules = repo.getActiveWildcardsCachedInternal()
        if (rules.isEmpty()) return null
        val now = java.util.Calendar.getInstance()
        for (rule in rules) {
            if (rule.matchesNow(ctx.number, now)) {
                return BlockResult.block("wildcard", "blocked", rule.description, ruleId = rule.id)
            }
        }
        return null
    }
}

/**
 * Length-locked `#` wildcard rules (A5, Saracroche-style). Cached list;
 * invalidated on edit. Separate from [WildcardChecker] so the two rule
 * types can coexist without one semantically swallowing the other.
 *
 * A7 schedule gating: each rule may carry a day/hour window. We build
 * one [java.util.Calendar] for the whole check so all rules share the
 * same "now" — relevant when a call arrives right at a schedule boundary.
 */
internal class HashWildcardChecker(
    private val repo: SpamRepositoryImpl,
    private val hashWildcardMatcher: HashWildcardMatcher,
) : IChecker {
    override val priority = CheckerPriority.HASH_WILDCARD_RULE
    override val name = "hash_wildcard"

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val rules = repo.getActiveHashWildcardsCachedInternal()
        if (rules.isEmpty()) return null
        val now = java.util.Calendar.getInstance()
        for (rule in rules) {
            if (rule.matchesNow(ctx.number, now, hashWildcardMatcher)) {
                val detail = rule.description.ifBlank { rule.pattern }
                return BlockResult.block("hash_wildcard", "blocked", detail, ruleId = rule.id)
            }
        }
        return null
    }
}

// ─────────────────────────────────────────────────────────────────────
// Conditional allow-throughs — placed BELOW explicit blocks so
// intentional user rules are not overridden by "we called them recently".
// ─────────────────────────────────────────────────────────────────────

internal class RecentlyDialedChecker(
    private val appContext: Context,
    private val callbackDetector: CallbackDetector,
) : IChecker {
    override val priority = CheckerPriority.RECENTLY_DIALED
    override val name = "recently_dialed"

    override suspend fun check(ctx: CheckContext): BlockResult? =
        if (callbackDetector.wasRecentlyDialed(appContext, ctx.number)) {
            BlockResult.allow("recently_dialed")
        } else {
            null
        }
}

internal class AnsweredCallerChecker(
    private val appContext: Context,
    private val callbackDetector: CallbackDetector,
) : IChecker {
    override val priority = CheckerPriority.ANSWERED_CALLER
    override val name = "answered_caller"

    override suspend fun isEnabled(ctx: CheckContext): Boolean = ctx.prefs[SpamRepository.KEY_ANSWERED_CALLER_TRUST] ?: true

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val threshold =
            (
                ctx.prefs[SpamRepository.KEY_ANSWERED_CALLER_THRESHOLD]
                    ?: CallbackDetector.DEFAULT_ANSWERED_CALLER_THRESHOLD
            ).coerceAtLeast(1)
        val windowDays =
            (
                ctx.prefs[SpamRepository.KEY_ANSWERED_CALLER_WINDOW_DAYS]
                    ?: CallbackDetector.DEFAULT_ANSWERED_CALLER_WINDOW_DAYS
            ).coerceAtLeast(1)

        val wasAnsweredRepeatedly =
            if (ctx.prefs[SpamRepository.KEY_ANSWER_HANG_UP] == true) {
                callbackDetector.wasAnsweredRepeatedly(
                    appContext,
                    ctx.number,
                    windowDays,
                    threshold,
                    maxOf(
                        CallbackDetector.MIN_ANSWERED_CALL_DURATION_SECONDS,
                        CallbackDetector.AUTO_ANSWER_MIN_TRUSTED_SECONDS,
                    ),
                )
            } else {
                callbackDetector.wasAnsweredRepeatedly(appContext, ctx.number, windowDays, threshold)
            }

        return if (wasAnsweredRepeatedly) {
            BlockResult.allow("answered_caller")
        } else {
            null
        }
    }
}

internal class EmergencyCallbackChecker(
    private val appContext: Context,
    private val callbackDetector: CallbackDetector,
) : IChecker {
    override val priority = CheckerPriority.EMERGENCY_CALLBACK
    override val name = "emergency_callback"

    override suspend fun isEnabled(ctx: CheckContext): Boolean = ctx.prefs[SpamRepository.KEY_EMERGENCY_CALLBACK_GRACE] ?: true

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val windowMinutes =
            (
                ctx.prefs[SpamRepository.KEY_EMERGENCY_CALLBACK_WINDOW_MINUTES]
                    ?: CallbackDetector.DEFAULT_EMERGENCY_CALLBACK_WINDOW_MINUTES
            ).coerceAtLeast(1)

        return if (callbackDetector.hasRecentEmergencyCall(appContext, windowMinutes)) {
            BlockResult.allow("emergency_callback")
        } else {
            null
        }
    }
}

internal class RepeatedUrgentChecker(
    private val appContext: Context,
    private val callbackDetector: CallbackDetector,
) : IChecker {
    override val priority = CheckerPriority.REPEATED_URGENT
    override val name = "repeated_urgent"

    override suspend fun check(ctx: CheckContext): BlockResult? =
        if (
            callbackDetector.isRepeatedUrgentCall(
                appContext,
                ctx.number,
                minIncomingDurationSeconds =
                    if (ctx.prefs[SpamRepository.KEY_ANSWER_HANG_UP] == true) {
                        CallbackDetector.AUTO_ANSWER_MIN_TRUSTED_SECONDS
                    } else {
                        0
                    },
            )
        ) {
            BlockResult.allow("repeated_urgent")
        } else {
            null
        }
}

/**
 * Allows a call when its carrier-presented CNAP name matches a user pattern.
 * This is intentionally below every explicit number/prefix/wildcard/system
 * block but above regional and statistical rules.
 */
internal class CallerNameTrustChecker : IChecker {
    override val priority = CheckerPriority.CALLER_NAME_TRUST
    override val name = "caller_name_trust"

    override suspend fun isEnabled(ctx: CheckContext): Boolean =
        ctx.smsBody == null &&
            ctx.callerName?.isNotBlank() == true &&
            !ctx.prefs[SpamRepository.KEY_CNAP_TRUST_PATTERNS].isNullOrEmpty()

    override suspend fun check(ctx: CheckContext): BlockResult? =
        decidePure(
            presentedName = ctx.callerName,
            patterns = ctx.prefs[SpamRepository.KEY_CNAP_TRUST_PATTERNS].orEmpty(),
        )

    companion object {
        internal fun decidePure(
            presentedName: String?,
            patterns: Set<String>,
        ): BlockResult? =
            if (RegionRules.matchesPresentedName(presentedName, patterns)) {
                BlockResult.allow("caller_name_trust")
            } else {
                null
            }
    }
}

/**
 * Blocks a call when its carrier-presented caller name matches a user pattern.
 * This intentionally runs near the bottom of the call chain: explicit number
 * rules and every behavioral or carrier trust allow remain authoritative.
 */
internal class CallerNameBlockChecker : IChecker {
    override val priority = CheckerPriority.CALLER_NAME_BLOCK
    override val name = "caller_name"
    override val isAutomatic = true

    override suspend fun isEnabled(ctx: CheckContext): Boolean =
        ctx.smsBody == null &&
            ctx.callerName?.isNotBlank() == true &&
            !ctx.prefs[SpamRepository.KEY_CNAP_BLOCK_PATTERNS].isNullOrEmpty()

    override suspend fun check(ctx: CheckContext): BlockResult? =
        decidePure(
            presentedName = ctx.callerName,
            patterns = ctx.prefs[SpamRepository.KEY_CNAP_BLOCK_PATTERNS].orEmpty(),
            descriptionForName = { callerName ->
                ctx.appContext.getString(R.string.block_reason_caller_name, callerName)
            },
        )

    companion object {
        internal fun decidePure(
            presentedName: String?,
            patterns: Set<String>,
            descriptionForName: (String) -> String = { callerName ->
                "Blocked — caller name $callerName matched a name rule"
            },
        ): BlockResult? {
            val normalizedName = RegionRules.normalizePresentedName(presentedName)
            if (!RegionRules.matchesPresentedName(normalizedName, patterns)) return null
            return BlockResult.block(
                matchSource = "caller_name",
                type = "caller_name",
                description = descriptionForName(normalizedName),
            )
        }
    }
}

/**
 * Opt-in: blocks calls from other countries, except the ones the user allows
 * ([InternationalCalls]). It needs the country a SIM or the network reports,
 * and blocks nothing without one. The user's contacts always ring, also when
 * contacts aren't trusted for everything else, so without access to them it
 * can't tell who to let through and blocks nothing either.
 */
internal class InternationalCallChecker(
    private val homeCountry: (Context) -> String? = PhoneIdentityCanonicalizer::cachedCarrierRegion,
    private val contactsReadable: (Context) -> Boolean = {
        CallShieldPermissions.isPermissionGranted(it, Manifest.permission.READ_CONTACTS)
    },
    private val isContact: (Context, String) -> Boolean,
) : IChecker {
    override val priority = CheckerPriority.INTERNATIONAL_BLOCK
    override val name = MATCH_SOURCE

    override suspend fun isEnabled(ctx: CheckContext): Boolean = ctx.smsBody == null && ctx.prefs[SpamRepository.KEY_BLOCK_INTERNATIONAL] == true

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val homes = listOfNotNull(homeCountry(ctx.appContext)) + ctx.otherSimRegions
        val call = abroadFromEvery(homes) { InternationalCalls.abroad(ctx.number, it) } ?: return null
        if (InternationalCalls.isAllowed(call, ctx.prefs[SpamRepository.KEY_INTERNATIONAL_ALLOWED].orEmpty())) return null
        if (!contactsReadable(ctx.appContext) || isContact(ctx.appContext, ctx.number)) return null
        return BlockResult.block(matchSource = MATCH_SOURCE, type = MATCH_SOURCE, description = description(ctx.appContext, call))
    }

    private fun description(
        context: Context,
        call: InternationalCalls.Abroad,
    ): String {
        val country = call.countryIso ?: return context.getString(R.string.block_reason_international)
        val name = CallerCountry.displayName(country, context.resources.configuration.locales[0])
        return context.getString(R.string.block_reason_international_from, name)
    }

    companion object {
        const val MATCH_SOURCE = "international"
    }
}

/** Blocks calls from outside the NANP regions and country calling codes the user allows. */
internal class RegionBlockChecker(
    private val homeRegion: (Context) -> String? = phoneHomeRegion,
) : IChecker {
    override val priority = CheckerPriority.REGION_BLOCK
    override val name = "region_block"
    override val isAutomatic = true

    override suspend fun isEnabled(ctx: CheckContext): Boolean =
        ctx.smsBody == null &&
            (ctx.prefs[SpamRepository.KEY_REGION_BLOCK] ?: false) &&
            !ctx.prefs[SpamRepository.KEY_ALLOWED_REGIONS].isNullOrEmpty()

    override suspend fun check(ctx: CheckContext): BlockResult? =
        decidePure(
            number = ctx.number,
            allowedRegions = ctx.prefs[SpamRepository.KEY_ALLOWED_REGIONS].orEmpty(),
            descriptionForRegion = { region ->
                if (region == null) {
                    ctx.appContext.getString(R.string.block_reason_out_of_region_unknown)
                } else {
                    ctx.appContext.getString(R.string.block_reason_out_of_region, region)
                }
            },
            // Only a bare (national-form) number needs the phone's home region.
            homeRegionIso = if (ctx.number.startsWith("+")) null else homeRegion(ctx.appContext),
        )

    companion object {
        internal fun decidePure(
            number: String,
            allowedRegions: Set<String>,
            descriptionForRegion: (String?) -> String = { region ->
                "Blocked — ${region ?: "international or unknown"} is outside allowed regions"
            },
            homeRegionIso: String? = null,
        ): BlockResult? {
            if (!RegionRules.isOutsideAllowedRegions(number, allowedRegions, homeRegionIso)) return null
            val region = RegionRules.regionCode(number, homeRegionIso)
            return BlockResult.block(
                matchSource = "region_block",
                type = "out_of_region",
                description = descriptionForRegion(region),
            )
        }
    }
}

/**
 * Side-effect-only checker that records the call into the bounded local
 * campaign detector. Placed after the recently-dialed / repeated-urgent
 * allows so family / coworkers / repeat-callback numbers don't poison the
 * campaign bucket for their NPA-NXX.
 *
 * Non-realtime invocations (historical scans) skip the record to avoid
 * flagging old prefixes as active campaigns.
 *
 * SMS checks reuse the voice-call checker chain (`isSpamSms` delegates to
 * `isSpam` with a non-null `smsBody`). The campaign detector tracks *call*
 * bursts, so SMS senders must not be recorded into it — otherwise a burst of
 * legitimate SMS from a single carrier prefix could trip campaign-burst
 * blocking of real voice calls from that same NPA-NXX.
 */
internal class CampaignRecorderChecker(
    private val campaignDetector: CampaignDetector,
) : IChecker {
    override val priority = CheckerPriority.CAMPAIGN_RECORDER
    override val name = "campaign_recorder"
    override val isAutomatic = true

    override suspend fun check(ctx: CheckContext): BlockResult? {
        // Campaigns are grouped by NPA-NXX, which only a North American number has.
        if (ctx.numberingPlan == NumberingPlan.NANP && shouldRecord(realtimeCall = ctx.realtimeCall, isSms = ctx.smsBody != null)) {
            campaignDetector.recordCall(ctx.number)
        }
        return null // never blocks
    }

    companion object {
        /**
         * Record only live *voice* calls. Historical re-scans (`realtimeCall`
         * false) must not fabricate active campaigns, and SMS checks (non-null
         * `smsBody`, which reuse this call chain) must not feed the call-burst
         * detector — otherwise an SMS burst from one prefix could trip
         * campaign-burst blocking of real voice calls from that NPA-NXX.
         */
        fun shouldRecord(
            realtimeCall: Boolean,
            isSms: Boolean,
        ): Boolean = realtimeCall && !isSms
    }
}

// ─────────────────────────────────────────────────────────────────────
// Weaker blocks — temporal, statistical, heuristic, ML
// ─────────────────────────────────────────────────────────────────────

internal class TimeBlockChecker : IChecker {
    override val priority = CheckerPriority.TIME_BLOCK
    override val name = "time_block"

    // Quiet hours is a CALLS feature ("Block all non-contact calls during set
    // hours") and a REALTIME one: an SMS/RCS re-scored through the shared
    // chain must not have its OTP/bank/delivery notification cancelled and
    // logged as "blocked during quiet hours", and a historical scan must not
    // flag old entries based on the wall-clock hour the scan happens to run.
    // Same contract ContactsOnlyChecker documents for its smsBody gate.
    override suspend fun isEnabled(ctx: CheckContext): Boolean =
        (ctx.prefs[SpamRepository.KEY_TIME_BLOCK] ?: false) &&
            ctx.realtimeCall &&
            ctx.smsBody == null

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val start = (ctx.prefs[SpamRepository.KEY_TIME_BLOCK_START] ?: 22).coerceIn(0, 23)
        val end = (ctx.prefs[SpamRepository.KEY_TIME_BLOCK_END] ?: 7).coerceIn(0, 23)

        val now = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return if (isInQuietWindow(now, start, end)) {
            BlockResult.block("time_block", "unknown", ctx.appContext.getString(R.string.block_reason_quiet_hours))
        } else {
            null
        }
    }

    companion object {
        /**
         * Whether [nowHour] falls inside the quiet-hours window.
         *
         * Pure so the window arithmetic is testable: [check] reads the wall
         * clock directly, which left the only branches that actually block or
         * pass a real call without direct coverage.
         */
        internal fun isInQuietWindow(
            nowHour: Int,
            start: Int,
            end: Int,
        ): Boolean =
            when {
                // Matching start/end means a 24-hour window — the Settings
                // screen promises exactly that ("quiet-hours blocking runs
                // all day"), and TimeSchedule uses the same convention.
                start == end -> true

                // End-exclusive: a 9→17 window stops blocking at 17:00.
                start < end -> nowHour in start until end

                else -> nowHour >= start || nowHour < end // overnight wrap
            }
    }
}

internal class FrequencyEscalationChecker(
    private val repo: SpamRepositoryImpl,
) : IChecker {
    override val priority = CheckerPriority.FREQUENCY_ESCALATION
    override val name = "frequency"
    override val isAutomatic = true

    override suspend fun isEnabled(ctx: CheckContext): Boolean =
        shouldRun(
            settingEnabled = ctx.prefs[SpamRepository.KEY_FREQ_ESCALATION] ?: true,
            isSms = ctx.smsBody != null,
        )

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val windowMs = 7 * 86_400_000L // 7-day window
        val freq = repo.getCallFrequencySinceInternal(ctx.number, System.currentTimeMillis() - windowMs)
        val threshold = (ctx.prefs[SpamRepository.KEY_FREQ_THRESHOLD] ?: 3).coerceAtLeast(2)
        return if (freq >= threshold) {
            BlockResult.block(
                "frequency",
                "repeat_caller",
                ctx.appContext.resources.getQuantityString(R.plurals.block_reason_frequency, freq, freq),
            )
        } else {
            null
        }
    }

    companion object {
        internal fun shouldRun(
            settingEnabled: Boolean,
            isSms: Boolean,
        ): Boolean = settingEnabled && !isSms
    }
}

internal class HeuristicChecker(
    private val repo: SpamRepositoryImpl,
    private val appContext: Context,
    private val spamHeuristics: SpamHeuristics,
) : IChecker {
    override val priority = CheckerPriority.HEURISTIC
    override val name = "heuristic"
    override val isAutomatic = true

    override suspend fun isEnabled(ctx: CheckContext): Boolean = ctx.prefs[SpamRepository.KEY_HEURISTICS] ?: true

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val recentBlocked = repo.getRecentBlockedNumbersInternal(System.currentTimeMillis() - 3_600_000L)
        val sms = smsBodyForAnalysis(ctx)

        val hResult =
            spamHeuristics.analyze(
                context = appContext,
                number = ctx.number,
                numberingPlan = ctx.numberingPlan,
                smsBody = sms,
                recentBlockedNumbers = recentBlocked.map { it.number to it.timestamp },
                enableNeighborSpoof = ctx.prefs[SpamRepository.KEY_NEIGHBOR_SPOOF] ?: true,
                senderProvenance = ctx.senderProvenance,
                homeRegionIso = ctx.homeRegionIso,
            )

        val aggressive = ctx.prefs[SpamRepository.KEY_AGGRESSIVE_MODE] ?: false
        val threshold = if (aggressive) AGGRESSIVE_BLOCK_THRESHOLD else BLOCK_THRESHOLD

        if (hResult.score >= threshold) {
            return BlockResult.block(
                matchSource = "heuristic",
                type = classifyHeuristicReasons(hResult.reasons),
                description =
                    hResult.reasons
                        .map { reason ->
                            when (reason) {
                                "sender_provenance_unverified" -> {
                                    appContext.getString(
                                        R.string.block_reason_sender_provenance_unverified,
                                        ctx.senderProvenance?.regionIso.orEmpty(),
                                    )
                                }

                                "sender_provenance_unassigned" -> {
                                    appContext.getString(
                                        R.string.block_reason_sender_provenance_unassigned,
                                        ctx.senderProvenance?.matchedPrefix.orEmpty(),
                                        ctx.senderProvenance?.regionIso.orEmpty(),
                                    )
                                }

                                else -> {
                                    signalLabel(appContext, reason)
                                }
                            }
                        }.joinSignalLabels(appContext),
                confidence = hResult.score,
                signals = hResult.reasons,
            )
        }

        // Suspicious-but-not-blocked warning (realtime CALLS only, score 30..threshold).
        // Guard on smsBody == null so a suspicious SMS re-scored through the shared
        // chain never pops an incoming-call overlay or fires live caller lookups.
        // The screening service shows it once it knows a later checker didn't
        // reject the call, so a rejected call never flashes it.
        if (ctx.realtimeCall && ctx.smsBody == null && hResult.score in 30 until threshold) {
            ctx.suspicion = CallSuspicion(hResult.score, hResult.reasons.firstOrNull() ?: "suspicious")
        }
        return null
    }

    private fun classifyHeuristicReasons(reasons: List<String>): String =
        when {
            "premium_rate" in reasons -> "premium_scam"
            "wangiri_country" in reasons -> "wangiri_scam"
            "neighbor_spoof" in reasons -> "spoofed"
            "rapid_fire" in reasons -> "robocall"
            "spam_keywords" in reasons -> "sms_spam"
            "shortened_url" in reasons || "suspicious_tld" in reasons -> "phishing"
            "voip_spam_range" in reasons -> "robocall"
            else -> "suspicious"
        }

    internal companion object {
        const val BLOCK_THRESHOLD = 60
        const val AGGRESSIVE_BLOCK_THRESHOLD = 30

        fun smsBodyForAnalysis(ctx: CheckContext): String? =
            ctx.smsBody.takeIf {
                (ctx.prefs[SpamRepository.KEY_SMS_CONTENT] ?: true) && !ctx.smsContextTrusted
            }
    }
}

internal class CampaignBurstChecker(
    private val campaignDetector: CampaignDetector,
) : IChecker {
    override val priority = CheckerPriority.CAMPAIGN_BURST
    override val name = "campaign_burst"
    override val isAutomatic = true

    override suspend fun check(ctx: CheckContext): BlockResult? {
        if (ctx.numberingPlan != NumberingPlan.NANP) return null
        val lookupBudget = ctx.timeLeftMillis().coerceAtMost(CAMPAIGN_LOOKUP_BUDGET_MS)
        if (lookupBudget <= 0L) return null
        val evidence =
            withTimeoutOrNull(lookupBudget) {
                campaignDetector.getCampaignEvidence(ctx.number)
            } ?: return null
        if (!evidence.isActive) return null
        val resources = ctx.appContext.resources
        val details =
            buildList {
                add(
                    resources.getString(
                        R.string.block_reason_campaign_neighbors,
                        resources.getQuantityString(
                            R.plurals.block_reason_campaign_neighbor_numbers,
                            evidence.distinctNumberCount,
                            evidence.distinctNumberCount,
                        ),
                        resources.getQuantityString(
                            R.plurals.block_reason_campaign_calls,
                            evidence.observationCount,
                            evidence.observationCount,
                        ),
                    ),
                )
                if (evidence.repeatedNumberCount > 0) {
                    add(
                        resources.getQuantityString(
                            R.plurals.block_reason_campaign_repeats,
                            evidence.repeatedNumberCount,
                            evidence.repeatedNumberCount,
                        ),
                    )
                }
                if (evidence.sourceAgreementCount > 0) {
                    add(
                        resources.getQuantityString(
                            R.plurals.block_reason_campaign_sources,
                            evidence.sourceAgreementCount,
                            evidence.sourceAgreementCount,
                        ),
                    )
                }
            }.joinToString(resources.getString(R.string.block_reason_detail_separator))
        return BlockResult.block(
            matchSource = "campaign_burst",
            type = "robocall",
            description = resources.getString(R.string.block_reason_campaign, details),
            confidence = 75,
        )
    }

    companion object {
        private const val CAMPAIGN_LOOKUP_BUDGET_MS = 250L
    }
}

internal class MlScorerChecker(
    private val spamMLScorer: SpamMLScorer,
) : IChecker {
    override val priority = CheckerPriority.ML_SCORER
    override val name = "ml_scorer"
    override val isAutomatic = true

    override suspend fun isEnabled(ctx: CheckContext): Boolean = ctx.prefs[SpamRepository.KEY_ML_SCORER] ?: true

    override suspend fun check(ctx: CheckContext): BlockResult? {
        // The model learned North American numbers only, and on a phone elsewhere
        // ten bare digits are some other plan's number.
        if (ctx.numberingPlan != NumberingPlan.NANP) return null
        val verdict = spamMLScorer.verdict(ctx.number, ctx.callerIdentity)
        return if (verdict.isSpam) {
            BlockResult.block(
                matchSource = "ml_scorer",
                type = "robocall",
                description =
                    listOfNotNull(
                        ctx.appContext.getString(R.string.block_reason_ml, verdict.confidence),
                        describeIdentityEvidence(ctx.appContext, ctx.callerIdentity),
                    ).joinToString(ctx.appContext.getString(R.string.block_reason_sentence_separator)),
                confidence = verdict.confidence,
            )
        } else {
            null
        }
    }
}

// ─────────────────────────────────────────────────────────────────────
// SMS-only extensions — run after the shared chain passes, only for SMS
// ─────────────────────────────────────────────────────────────────────

/** Adapts the SMS context trust evaluator to the shared checker chain. */
internal class SmsContextTrustChecker : IChecker {
    override val priority = CheckerPriority.SMS_CONTEXT_TRUST // sits at trust tier
    override val name = "sms_context"

    override suspend fun check(ctx: CheckContext): BlockResult? =
        if (ctx.smsContextTrusted) {
            BlockResult.allow("sms_context")
        } else {
            null
        }
}

/**
 * Some carriers rewrite an unregistered SMS sender ID to a fixed warning label:
 * Singapore to "Likely-SCAM", Ireland to "Likely Scam" (since 2025-07-03) and
 * Australia to "Unverified" (since 2026-07-01). A text whose sender is exactly
 * one of those labels is flagged. "Unverified" could be an ordinary sender name
 * elsewhere, so it counts only when the SIM that received the text is
 * Australian. A sender the user trusts still gets through.
 *
 * The receiving SIM is read on every "Unverified" text, never cached: on a
 * dual-SIM phone it isn't the home region's SIM, and a SIM that was still
 * locked at boot reads empty until it's unlocked. An empty reading falls back
 * to [homeRegionIso].
 */
internal class CarrierScamLabelChecker(
    private val receivingSimCountry: (Context, Int?) -> String? = ::receivingSimCountryIso,
) : IChecker {
    override val priority = CheckerPriority.SMS_CARRIER_LABEL
    override val name = "carrier_label"

    override suspend fun isEnabled(ctx: CheckContext): Boolean = ctx.trustedAllowSource == null

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val label =
            carrierScamLabel(ctx.number) {
                receivingSimCountry(ctx.appContext, ctx.subscriptionId)?.takeIf { it.isNotBlank() } ?: ctx.homeRegionIso
            } ?: return null
        return BlockResult.block(
            matchSource = "carrier_label",
            type = "sms_spam",
            description = ctx.appContext.getString(R.string.block_reason_carrier_label, label),
            confidence = CARRIER_LABEL_CONFIDENCE,
        )
    }

    companion object {
        private const val CARRIER_LABEL_CONFIDENCE = 90

        /** The carrier's own spelling of the label [sender] is, or null when it isn't one. */
        fun carrierScamLabel(
            sender: String,
            homeRegionIso: String?,
        ): String? = carrierScamLabel(sender) { homeRegionIso }

        /** As above, with the region read only for a label that depends on it. */
        private inline fun carrierScamLabel(
            sender: String,
            regionIso: () -> String?,
        ): String? =
            when (sender.trim().uppercase(java.util.Locale.ROOT)) {
                "LIKELY-SCAM" -> "Likely-SCAM"
                "LIKELY SCAM" -> "Likely Scam"
                "UNVERIFIED" -> "Unverified".takeIf { regionIso().equals("AU", ignoreCase = true) }
                else -> null
            }
    }
}

/**
 * The country of the SIM on [subscriptionId], or of the default SIM when the
 * id is missing or invalid. Empty while that SIM is locked or absent.
 */
internal fun receivingSimCountryIso(
    context: Context,
    subscriptionId: Int?,
): String? {
    val telephony = context.getSystemService(TelephonyManager::class.java) ?: return null
    val receiving =
        subscriptionId
            ?.takeIf { SubscriptionManager.isValidSubscriptionId(it) }
            ?.let { runCatching { telephony.createForSubscriptionId(it) }.getOrNull() }
            ?: telephony
    return runCatching { receiving.simCountryIso }.getOrNull()
}

internal class SmsBurstChecker(
    private val appContext: Context,
    private val smsContextChecker: SmsContextChecker,
) : IChecker {
    override val priority = CheckerPriority.SMS_BURST
    override val name = "sms_burst"

    // Yield to an explicit user-intent allow (whitelist/contact/temp-allow) —
    // a trusted sender must not be blocked as a burst.
    override suspend fun isEnabled(ctx: CheckContext): Boolean = ctx.trustedAllowSource == null && (ctx.prefs[SpamRepository.KEY_SMS_BURST] ?: true)

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val signal =
            smsContextChecker.findRecentBurst(
                appContext,
                ctx.number,
                // Historical scans re-score messages that already sit in the
                // provider — counting a phantom "current" message on top
                // double-counts the scanned row.
                countCurrentMessage = ctx.realtimeCall,
            ) ?: return null
        return BlockResult.block(
            matchSource = "sms_burst",
            type = "sms_spam",
            description = signal.description,
            confidence = SMS_BURST_CONFIDENCE,
        )
    }

    private companion object {
        const val SMS_BURST_CONFIDENCE = 85
    }
}

internal class SmsKeywordChecker(
    private val repo: SpamRepositoryImpl,
) : IChecker {
    override val priority = CheckerPriority.SMS_KEYWORD
    override val name = "keyword"

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val body = ctx.smsBody ?: return null
        val rule = repo.firstKeywordRuleMatch(body) ?: return null
        return BlockResult.block(
            "keyword",
            "sms_spam",
            ctx.appContext.getString(R.string.block_reason_keyword, rule.keyword),
            ruleId = rule.id,
        )
    }
}

internal class SmsContentChecker(
    private val smsContentAnalyzer: SmsContentAnalyzer,
) : IChecker {
    override val priority = CheckerPriority.SMS_CONTENT
    override val name = "sms_content"

    // Yield to an explicit user-intent allow — a trusted sender's message must
    // not be blocked by content heuristics.
    override suspend fun isEnabled(ctx: CheckContext): Boolean = ctx.trustedAllowSource == null && (ctx.prefs[SpamRepository.KEY_SMS_CONTENT] ?: true)

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val body = ctx.smsBody ?: return null
        val result = smsContentAnalyzer.analyze(body, firstContact = ctx.smsFirstContact)
        val aggressive = ctx.prefs[SpamRepository.KEY_AGGRESSIVE_MODE] ?: false
        val threshold = if (aggressive) 25 else 50
        return if (result.score >= threshold) {
            BlockResult.block(
                matchSource = "sms_content",
                type = "sms_spam",
                description = result.reasons.map { signalLabel(ctx.appContext, it) }.joinSignalLabels(ctx.appContext),
                confidence = result.score,
                signals = result.reasons,
            )
        } else {
            null
        }
    }
}
