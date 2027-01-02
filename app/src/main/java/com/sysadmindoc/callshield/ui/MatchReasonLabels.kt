package com.sysadmindoc.callshield.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.SourceDescriptions
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.remote.UrlSafetyChecker
import com.sysadmindoc.callshield.data.remote.UrlThreatCategory
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import com.sysadmindoc.callshield.domain.model.BlockReasonGroup
import com.sysadmindoc.callshield.domain.model.CallerIdentity
import com.sysadmindoc.callshield.domain.model.CallerIdentitySignals
import com.sysadmindoc.callshield.domain.model.IdentityEvidence
import com.sysadmindoc.callshield.service.overlayReasonLabelRes

/**
 * Resource id for a spam `type` token, or null when it is not one we know.
 *
 * Non-composable so non-UI callers (share text, notifications) can localize
 * the same way the screens do instead of falling back to `replace("_", " ")`,
 * which leaks internal tokens like "debt collector" / "ai voice" verbatim.
 */
fun spamTypeLabelRes(type: String): Int? =
    when (type.trim().lowercase()) {
        "spam" -> R.string.spam_type_spam
        "robocall" -> R.string.spam_type_robocall
        "scam" -> R.string.spam_type_scam
        "telemarketer" -> R.string.spam_type_telemarketer
        "debt_collector" -> R.string.spam_type_debt_collector
        "sms_spam" -> R.string.spam_type_sms_spam
        "ai_voice" -> R.string.spam_type_ai_voice
        "survey" -> R.string.spam_type_survey
        "political" -> R.string.spam_type_political
        "phishing" -> R.string.spam_type_phishing
        "spoofed" -> R.string.spam_type_spoofed
        "user_blocked" -> R.string.spam_type_user_blocked
        "caller_name" -> R.string.spam_type_caller_name
        "out_of_region" -> R.string.spam_type_out_of_region
        "international" -> R.string.spam_type_international
        "premium_scam" -> R.string.spam_type_premium_scam
        "wangiri_scam" -> R.string.spam_type_wangiri_scam
        "suspicious" -> R.string.spam_type_suspicious
        "unknown" -> R.string.spam_type_unknown
        else -> null
    }

/** Localized display label for a spam `type` token. */
fun localizedSpamType(
    context: android.content.Context,
    type: String,
): String =
    spamTypeLabelRes(type)
        ?.let(context::getString)
        ?: context.getString(R.string.spam_type_other)

@Composable
fun friendlySpamTypeLabel(type: String): String =
    spamTypeLabelRes(type)
        ?.let { stringResource(it) }
        ?: stringResource(R.string.spam_type_other)

/**
 * Resource id for a heuristic or message-content signal token, or null when
 * it is not one we know. Tokens a call can raise share the overlay's wording.
 */
fun signalLabelRes(signal: String): Int? =
    when (signal.trim().lowercase().replace(' ', '_')) {
        "oversized_body" -> R.string.signal_oversized_body
        "excessive_caps" -> R.string.signal_excessive_caps
        "callback_number" -> R.string.signal_callback_number
        "special_chars" -> R.string.signal_special_chars
        "short_msg_with_url" -> R.string.signal_short_message_with_link
        "disguised_text" -> R.string.signal_disguised_text
        "reply_bait" -> R.string.signal_reply_bait
        "call_lure" -> R.string.signal_call_lure
        "scam_wording" -> R.string.signal_scam_wording
        "remote_app" -> R.string.signal_remote_app
        "call_forwarding_code" -> R.string.signal_call_forwarding_code
        "spam_domain" -> R.string.signal_spam_domain
        "lookalike_host" -> R.string.signal_lookalike_host
        else -> overlayReasonLabelRes(signal)
    }

/** A signal in the app language; a token without a label still reads as words. */
fun signalLabel(
    context: android.content.Context,
    signal: String,
): String = signalLabelRes(signal)?.let(context::getString) ?: signal.replace('_', ' ')

/**
 * Joins signal labels for a block description, each once: two risky links
 * or a shortened link next to a suspicious one would otherwise repeat.
 */
fun List<String>.joinSignalLabels(context: android.content.Context): String = distinct().joinToString(context.getString(R.string.signal_list_separator))

/**
 * What the unsafe links in a message are, in the app language, each kind
 * once ("phishing, malware"). It fills the "contains a %s link" slot of the
 * phishing notification. The feeds' own detail codes ("verified_phish",
 * "feed_domain_match") never reach the user.
 */
fun urlThreatLabels(
    context: android.content.Context,
    results: List<UrlSafetyChecker.UrlCheckResult>,
): String =
    results
        .map { result ->
            context.getString(
                when {
                    result.threat == UrlSafetyChecker.KNOWN_SPAM_DOMAIN_THREAT -> R.string.url_threat_spam
                    result.category == UrlThreatCategory.PHISHING -> R.string.url_threat_phishing
                    result.category == UrlThreatCategory.MALWARE -> R.string.url_threat_malware
                    else -> R.string.url_threat_dangerous
                },
            )
        }.joinSignalLabels(context)

/**
 * The carrier identity evidence behind an ML verdict, in the app language, or
 * null when the call carried none.
 */
fun describeIdentityEvidence(
    context: android.content.Context,
    identity: CallerIdentity?,
): String? {
    val evidence = CallerIdentitySignals.assess(identity).evidence
    if (evidence.isEmpty()) return null
    val labels =
        evidence.map { item ->
            when (item) {
                is IdentityEvidence.Attestation -> {
                    val res = if (item.carrierPassed) R.string.identity_evidence_attestation else R.string.identity_evidence_attestation_unverified
                    context.getString(res, item.level)
                }

                IdentityEvidence.DnoListed -> {
                    context.getString(R.string.identity_evidence_dno_listed)
                }

                IdentityEvidence.UnassignedOrigin -> {
                    context.getString(R.string.identity_evidence_unassigned_origin)
                }

                IdentityEvidence.VoipLine -> {
                    context.getString(R.string.identity_evidence_line_voip)
                }

                IdentityEvidence.PrepaidLine -> {
                    context.getString(R.string.identity_evidence_line_prepaid)
                }

                IdentityEvidence.PremiumRateLine -> {
                    context.getString(R.string.identity_evidence_line_premium)
                }

                IdentityEvidence.RichCallData -> {
                    context.getString(R.string.identity_evidence_rich_call_data)
                }
            }
        }
    return context.getString(R.string.identity_evidence_summary, labels.joinToString(context.getString(R.string.identity_evidence_separator)))
}

/** Resource id for a stable, user-facing pipeline checker label. */
fun pipelineCheckerLabelRes(checkerName: String): Int =
    when (checkerName.trim().lowercase()) {
        "emergency_floor" -> R.string.lookup_checker_emergency_floor
        "otp_floor" -> R.string.lookup_checker_otp_floor
        "manual_whitelist" -> R.string.lookup_checker_manual_whitelist
        "contact_whitelist" -> R.string.lookup_checker_contact_whitelist
        "contacts_only" -> R.string.lookup_checker_contacts_only
        "stir_shaken_trusted" -> R.string.lookup_checker_stir_shaken_trusted
        "stir_shaken_failed" -> R.string.lookup_checker_stir_shaken_failed
        "temporary_allow" -> R.string.lookup_checker_temporary_allow
        "expecting_call" -> R.string.lookup_checker_expecting_call
        "system_block_list" -> R.string.lookup_checker_system_block_list
        "user_blocklist" -> R.string.lookup_checker_user_blocklist
        "inbound_only" -> R.string.lookup_checker_inbound_only
        "database" -> R.string.lookup_checker_database
        "db_prefix_expansion" -> R.string.lookup_checker_db_prefix_expansion
        "prefix" -> R.string.lookup_checker_prefix
        "regulatory_prefix" -> R.string.lookup_checker_regulatory_prefix
        "regulatory_allow" -> R.string.lookup_checker_regulatory_allow
        "wildcard" -> R.string.lookup_checker_wildcard
        "hash_wildcard" -> R.string.lookup_checker_hash_wildcard
        "recently_dialed" -> R.string.lookup_checker_recently_dialed
        "answered_caller" -> R.string.lookup_checker_answered_caller
        "emergency_callback" -> R.string.lookup_checker_emergency_callback
        "repeated_urgent" -> R.string.lookup_checker_repeated_urgent
        "caller_name" -> R.string.lookup_checker_caller_name
        "region_block" -> R.string.lookup_checker_region_block
        "international" -> R.string.lookup_checker_international
        "campaign_recorder" -> R.string.lookup_checker_campaign_recorder
        "time_block" -> R.string.lookup_checker_time_block
        "frequency" -> R.string.lookup_checker_frequency
        "heuristic" -> R.string.lookup_checker_heuristic
        "campaign_burst" -> R.string.lookup_checker_campaign_burst
        "ml_scorer" -> R.string.lookup_checker_ml_scorer
        "meeting_mode" -> R.string.lookup_checker_meeting_mode
        "sms_context" -> R.string.lookup_checker_sms_context
        "sms_burst" -> R.string.lookup_checker_sms_burst
        "carrier_label" -> R.string.lookup_checker_carrier_label
        "keyword" -> R.string.lookup_checker_keyword
        "sms_content" -> R.string.lookup_checker_sms_content
        "push_alert" -> R.string.lookup_checker_push_alert
        else -> R.string.lookup_checker_other
    }

/** Localized label that never exposes checker implementation identifiers. */
@Composable
fun friendlyPipelineCheckerLabel(checkerName: String): String = stringResource(pipelineCheckerLabelRes(checkerName))

/** Label for one of the Statistics 30-day groups. */
fun blockReasonGroupLabelRes(group: BlockReasonGroup): Int =
    when (group) {
        BlockReasonGroup.DATABASE -> R.string.stats_group_database
        BlockReasonGroup.COMMUNITY -> R.string.stats_group_community
        BlockReasonGroup.YOUR_RULES -> R.string.stats_group_your_rules
        BlockReasonGroup.ML -> R.string.stats_group_ml
        BlockReasonGroup.CAMPAIGNS -> R.string.stats_group_campaigns
        BlockReasonGroup.OTHER -> R.string.stats_group_other
    }

/** Stable localized label mapping used by every log/statistics surface. */
fun reasonCodeLabelRes(reasonCode: BlockReasonCode): Int =
    when (reasonCode) {
        BlockReasonCode.EMERGENCY_FLOOR -> R.string.stats_reason_emergency_floor
        BlockReasonCode.OTP_FLOOR -> R.string.stats_reason_otp_floor
        BlockReasonCode.DATABASE -> R.string.stats_reason_spam_database
        BlockReasonCode.DB_PREFIX_EXPANSION -> R.string.stats_reason_spam_database
        BlockReasonCode.HOT_LIST -> R.string.stats_reason_hot_list
        BlockReasonCode.CAMPAIGN_BURST -> R.string.stats_reason_live_campaign
        BlockReasonCode.HEURISTIC -> R.string.stats_reason_heuristic
        BlockReasonCode.SMS_CONTENT -> R.string.stats_reason_sms_content
        BlockReasonCode.CARRIER_LABEL -> R.string.stats_reason_carrier_label
        BlockReasonCode.SPAM_DOMAIN -> R.string.stats_reason_spam_domain
        BlockReasonCode.ML_SCORER -> R.string.stats_reason_ml_scorer
        BlockReasonCode.RCS_FILTER -> R.string.stats_reason_rcs_filter
        BlockReasonCode.STIR_SHAKEN_FAILED, BlockReasonCode.STIR_SHAKEN_TRUSTED -> R.string.stats_reason_stir_shaken
        BlockReasonCode.PREFIX, BlockReasonCode.REGION_BLOCK -> R.string.stats_reason_prefix_match
        BlockReasonCode.WILDCARD, BlockReasonCode.HASH_WILDCARD -> R.string.stats_reason_wildcard_rule
        BlockReasonCode.KEYWORD -> R.string.stats_reason_keyword_rule
        BlockReasonCode.FREQUENCY -> R.string.stats_reason_repeat_caller
        BlockReasonCode.TIME_BLOCK -> R.string.stats_reason_quiet_hours
        BlockReasonCode.USER_BLOCKLIST, BlockReasonCode.TEMPORARY_BLOCK -> R.string.stats_reason_manual_block
        BlockReasonCode.CATEGORY_POLICY -> R.string.stats_reason_category_policy
        BlockReasonCode.HIDDEN_NUMBER -> R.string.stats_reason_hidden_number
        BlockReasonCode.PIPELINE_DIAGNOSTIC -> R.string.stats_reason_pipeline_diagnostic
        BlockReasonCode.UNKNOWN -> R.string.stats_reason_unknown
        else -> pipelineCheckerLabelRes(reasonCode.wireValue)
    }

/**
 * Short, complete sentences for assistive technology. These intentionally do
 * not expose checker names, internal layers, or carrier-authentication
 * terminology that is useful in diagnostics but not useful when spoken aloud.
 */
fun blockReasonAccessibilityLabelRes(reasonCode: BlockReasonCode): Int =
    when (reasonCode) {
        BlockReasonCode.EMERGENCY_FLOOR -> R.string.accessibility_reason_emergency_floor
        BlockReasonCode.OTP_FLOOR -> R.string.accessibility_reason_otp_floor
        BlockReasonCode.EMERGENCY_CONTACT -> R.string.accessibility_reason_emergency_contact
        BlockReasonCode.MANUAL_WHITELIST -> R.string.accessibility_reason_manual_whitelist
        BlockReasonCode.CONTACT_WHITELIST -> R.string.accessibility_reason_contact_whitelist
        BlockReasonCode.CONTACTS_ONLY -> R.string.accessibility_reason_contacts_only
        BlockReasonCode.STIR_SHAKEN_TRUSTED -> R.string.accessibility_reason_stir_trusted
        BlockReasonCode.STIR_SHAKEN_FAILED -> R.string.accessibility_reason_stir_failed
        BlockReasonCode.TEMPORARY_ALLOW -> R.string.accessibility_reason_temporary_allow
        BlockReasonCode.EXPECTING_CALL -> R.string.accessibility_reason_expecting_call
        BlockReasonCode.TEMPORARY_BLOCK -> R.string.accessibility_reason_temporary_block
        BlockReasonCode.SYSTEM_BLOCK_LIST -> R.string.accessibility_reason_system_block_list
        BlockReasonCode.USER_BLOCKLIST -> R.string.accessibility_reason_user_blocklist
        BlockReasonCode.INBOUND_ONLY -> R.string.accessibility_reason_inbound_only
        BlockReasonCode.HIDDEN_NUMBER -> R.string.accessibility_reason_hidden_number
        BlockReasonCode.DATABASE -> R.string.accessibility_reason_database
        BlockReasonCode.DB_PREFIX_EXPANSION -> R.string.accessibility_reason_database_prefix
        BlockReasonCode.PREFIX -> R.string.accessibility_reason_prefix
        BlockReasonCode.REGION_BLOCK -> R.string.accessibility_reason_region
        BlockReasonCode.INTERNATIONAL_CALL -> R.string.accessibility_reason_international
        BlockReasonCode.REGULATORY_PREFIX -> R.string.accessibility_reason_regulatory_prefix
        BlockReasonCode.REGULATORY_ALLOW -> R.string.accessibility_reason_regulatory_allow
        BlockReasonCode.WILDCARD, BlockReasonCode.HASH_WILDCARD -> R.string.accessibility_reason_saved_pattern
        BlockReasonCode.RECENTLY_DIALED -> R.string.accessibility_reason_recently_dialed
        BlockReasonCode.ANSWERED_CALLER -> R.string.accessibility_reason_answered_caller
        BlockReasonCode.EMERGENCY_CALLBACK -> R.string.accessibility_reason_emergency_callback
        BlockReasonCode.REPEATED_URGENT -> R.string.accessibility_reason_repeated_urgent
        BlockReasonCode.CALLER_NAME_BLOCK -> R.string.accessibility_reason_caller_name_block
        BlockReasonCode.CAMPAIGN_RECORDER, BlockReasonCode.CAMPAIGN_BURST -> R.string.accessibility_reason_campaign
        BlockReasonCode.TIME_BLOCK -> R.string.accessibility_reason_quiet_hours
        BlockReasonCode.FREQUENCY -> R.string.accessibility_reason_frequency
        BlockReasonCode.HEURISTIC -> R.string.accessibility_reason_suspicious_patterns
        BlockReasonCode.ML_SCORER -> R.string.accessibility_reason_on_device_analysis
        BlockReasonCode.MEETING_MODE -> R.string.accessibility_reason_meeting_mode
        BlockReasonCode.HOT_LIST -> R.string.accessibility_reason_recent_reports
        BlockReasonCode.SPAM_DOMAIN -> R.string.accessibility_reason_spam_website
        BlockReasonCode.PUSH_ALERT -> R.string.accessibility_reason_push_alert
        BlockReasonCode.SMS_CONTEXT -> R.string.accessibility_reason_message_trust
        BlockReasonCode.SMS_BURST -> R.string.accessibility_reason_message_burst
        BlockReasonCode.CARRIER_LABEL -> R.string.accessibility_reason_carrier_label
        BlockReasonCode.KEYWORD -> R.string.accessibility_reason_keyword
        BlockReasonCode.SMS_CONTENT -> R.string.accessibility_reason_message_content
        BlockReasonCode.RCS_FILTER -> R.string.accessibility_reason_message_filter
        BlockReasonCode.CATEGORY_POLICY -> R.string.accessibility_reason_category
        BlockReasonCode.PIPELINE_DIAGNOSTIC -> R.string.accessibility_reason_degraded
        BlockReasonCode.UNKNOWN -> R.string.accessibility_reason_unknown
    }

/**
 * The spoken reason for a log row. A text is only ever flagged, never blocked,
 * so its reasons get their own sentences; allow reasons and the message-only
 * reasons already fit both.
 */
fun blockReasonAccessibilityLabelRes(
    reasonCode: BlockReasonCode,
    isCall: Boolean,
): Int =
    if (isCall) {
        blockReasonAccessibilityLabelRes(reasonCode)
    } else {
        when (reasonCode) {
            BlockReasonCode.DATABASE -> R.string.accessibility_message_reason_database

            BlockReasonCode.DB_PREFIX_EXPANSION, BlockReasonCode.PREFIX -> R.string.accessibility_message_reason_prefix

            BlockReasonCode.REGULATORY_PREFIX -> R.string.accessibility_message_reason_regulatory_prefix

            BlockReasonCode.HOT_LIST -> R.string.accessibility_message_reason_recent_reports

            BlockReasonCode.USER_BLOCKLIST, BlockReasonCode.TEMPORARY_BLOCK, BlockReasonCode.INBOUND_ONLY -> R.string.accessibility_message_reason_user_rule

            BlockReasonCode.WILDCARD, BlockReasonCode.HASH_WILDCARD -> R.string.accessibility_message_reason_saved_pattern

            BlockReasonCode.SYSTEM_BLOCK_LIST -> R.string.accessibility_message_reason_system_block_list

            BlockReasonCode.HIDDEN_NUMBER -> R.string.accessibility_message_reason_hidden_sender

            BlockReasonCode.HEURISTIC -> R.string.accessibility_message_reason_suspicious_patterns

            BlockReasonCode.ML_SCORER -> R.string.accessibility_message_reason_on_device_analysis

            BlockReasonCode.CAMPAIGN_RECORDER, BlockReasonCode.CAMPAIGN_BURST -> R.string.accessibility_message_reason_campaign

            BlockReasonCode.CATEGORY_POLICY -> R.string.accessibility_message_reason_category

            BlockReasonCode.STIR_SHAKEN_FAILED,
            BlockReasonCode.CALLER_NAME_BLOCK,
            BlockReasonCode.TIME_BLOCK,
            BlockReasonCode.CONTACTS_ONLY,
            BlockReasonCode.REGION_BLOCK,
            BlockReasonCode.INTERNATIONAL_CALL,
            BlockReasonCode.FREQUENCY,
            BlockReasonCode.UNKNOWN,
            -> R.string.accessibility_message_reason_unknown

            else -> blockReasonAccessibilityLabelRes(reasonCode)
        }
    }

/** A database row's description in words. A user's own note is shown as written. */
@Composable
fun readableNumberDescription(number: SpamNumber): String {
    val context = LocalContext.current
    return remember(context, number.description, number.source) {
        if (number.source == "user") number.description else SourceDescriptions.readable(context, number.description)
    }
}

/**
 * Localized display label for a stored reason. Legacy rows are converted by
 * [BlockReasonCode.fromStored] at this boundary; no UI surface parses a
 * free-form reason string or exposes an internal token.
 */
@Composable
fun friendlyMatchReasonLabel(reason: String): String = stringResource(reasonCodeLabelRes(BlockReasonCode.fromStored(reason)))
