@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.settings

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.RegulatoryPrefix
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatOverlay
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.ui.theme.GradientDivider
import com.sysadmindoc.callshield.ui.theme.PremiumCard
import kotlinx.coroutines.delay
import java.text.Normalizer
import java.util.Locale

/** Settings search (#62): the two tabs a setting can sit on. */
internal enum class SettingsTab(
    @param:StringRes val label: Int,
) {
    BASIC(R.string.settings_basic),
    ADVANCED(R.string.settings_advanced),
}

/**
 * One row Settings search can find. [keys] are SpamRepository's DataStore
 * keys the row sets (SettingsRenderCoverageTest checks every setting on
 * Settings has one); a help row that stores nothing has none. Text comes
 * from string resources at search time, so a translation or an imported
 * language file is what gets searched.
 */
internal data class SettingsSearchEntry(
    val id: String,
    val keys: List<String>,
    @param:StringRes val title: Int,
    @param:StringRes val description: Int?,
    val tab: SettingsTab,
    @param:StringRes val card: Int,
    val keywords: List<Int> = emptyList(),
) {
    /**
     * The switches this row waits for, nearest first. While one is off the row
     * isn't there, so the nearest that is lights up instead.
     */
    val shownBy: List<Int>
        get() =
            when (id) {
                "KEY_SELECTED_CONTACT_GROUPS" -> listOf(R.string.settings_contact_whitelist)

                "KEY_CALL_TIME_LIMIT_STRICT_UNKNOWN", "TRUSTED_PERSON" -> listOf(R.string.settings_call_time_limit)

                "KEY_HARD_BLOCK_STYLE" -> listOf(R.string.settings_silent_voicemail)

                "KEY_NOTIFICATION_SCREENING_PACKAGES" -> listOf(R.string.settings_rcs_filter)

                "KEY_PUSH_ALERT_DISABLED" -> listOf(R.string.settings_push_alert)

                "KEY_MEETING_MODE_APPS", "KEY_MEETING_MODE_CALENDAR" -> listOf(R.string.settings_meeting_mode_toggle)

                "KEY_SENIOR_CARE" -> emptyList()

                in MISSED_CALL_REMINDER_ROWS -> listOf(R.string.settings_senior_missed_call_reminders, R.string.settings_senior_care_toggle)

                // Any sound turned on shows these; the spoken caller is the plainest one.
                "KEY_SENIOR_SOUND_GAIN_DB", "KEY_SENIOR_SOUND_SHAPE", "KEY_SENIOR_SPEECH_ENGINE" -> listOf(R.string.settings_senior_speak_caller, R.string.settings_senior_care_toggle)

                else -> if (card == R.string.settings_senior_care) listOf(R.string.settings_senior_care_toggle) else emptyList()
            }

    private companion object {
        val MISSED_CALL_REMINDER_ROWS =
            setOf(
                "KEY_SENIOR_VARY_REMINDERS",
                "KEY_SENIOR_SPOKEN_REMINDER",
                "KEY_SENIOR_REMINDER_RECORDING",
                "KEY_SENIOR_REMINDER_CARD",
                "KEY_SENIOR_RECENTS_END_REMINDERS",
            )
    }
}

internal object SettingsSearchIndex {
    private fun basic(
        id: String,
        keys: List<String>,
        title: Int,
        description: Int?,
        card: Int,
        keywords: List<Int> = emptyList(),
    ) = SettingsSearchEntry(id, keys, title, description, SettingsTab.BASIC, card, keywords)

    private fun advanced(
        id: String,
        keys: List<String>,
        title: Int,
        description: Int?,
        card: Int,
        keywords: List<Int> = emptyList(),
    ) = SettingsSearchEntry(id, keys, title, description, SettingsTab.ADVANCED, card, keywords)

    private fun regulatory(
        key: String,
        prefix: RegulatoryPrefix,
    ) = advanced(key, listOf(key), prefix.titleRes, prefix.descriptionRes, R.string.settings_regulatory_prefixes)

    val entries: List<SettingsSearchEntry> =
        listOf(
            basic("KEY_ACTIVE_PROFILE", listOf("KEY_ACTIVE_PROFILE"), R.string.settings_protection_level, null, R.string.settings_protection_level, listOf(R.string.settings_restore_recommended)),
            // Blocking
            basic("KEY_BLOCK_CALLS", listOf("KEY_BLOCK_CALLS"), R.string.settings_block_spam_calls, R.string.settings_block_spam_calls_desc, R.string.settings_blocking),
            basic("KEY_BLOCK_SMS", listOf("KEY_BLOCK_SMS"), R.string.settings_block_spam_sms, R.string.settings_block_spam_sms_desc, R.string.settings_blocking),
            basic("KEY_BLOCK_UNKNOWN", listOf("KEY_BLOCK_UNKNOWN"), R.string.settings_block_unknown, R.string.settings_block_unknown_desc, R.string.settings_blocking),
            // Safety
            basic("KEY_CONTACT_WHITELIST", listOf("KEY_CONTACT_WHITELIST"), R.string.settings_contact_whitelist, R.string.settings_contact_whitelist_desc, R.string.settings_safety),
            basic("KEY_SELECTED_CONTACT_GROUPS", listOf("KEY_SELECTED_CONTACT_GROUPS"), R.string.settings_contact_scope, null, R.string.settings_safety),
            basic("KEY_CONTACTS_ONLY", listOf("KEY_CONTACTS_ONLY"), R.string.settings_contacts_only, R.string.settings_contacts_only_desc, R.string.settings_safety),
            basic("KEY_OUTGOING_RISK_WARNING", listOf("KEY_OUTGOING_RISK_WARNING"), R.string.settings_outgoing_risk_warning, R.string.settings_outgoing_risk_warning_desc, R.string.settings_safety),
            basic("KEY_OUTGOING_CALL_HOLD", listOf("KEY_OUTGOING_CALL_HOLD"), R.string.settings_outgoing_call_hold, R.string.settings_outgoing_call_hold_desc, R.string.settings_safety),
            basic("KEY_HIDE_CODES_DURING_CALLS", listOf("KEY_HIDE_CODES_DURING_CALLS"), R.string.settings_hide_codes, R.string.settings_hide_codes_desc, R.string.settings_safety),
            basic(
                "KEY_REMOTE_CONTROL_APP_WARNING",
                listOf("KEY_REMOTE_CONTROL_APP_WARNING"),
                R.string.settings_remote_control_app_warning,
                R.string.settings_remote_control_app_warning_desc,
                R.string.settings_safety,
            ),
            basic(
                "REGION_CNAP_RULES",
                listOf("KEY_REGION_BLOCK", "KEY_ALLOWED_REGIONS", "KEY_CNAP_BLOCK_PATTERNS"),
                R.string.settings_region_cnap_rules,
                null,
                R.string.settings_safety,
                listOf(R.string.region_rules_block_outside, R.string.region_rules_allowed_regions, R.string.cnap_block_patterns),
            ),
            basic(
                "KEY_BLOCK_INTERNATIONAL",
                listOf("KEY_BLOCK_INTERNATIONAL", "KEY_INTERNATIONAL_ALLOWED"),
                R.string.settings_block_international,
                R.string.settings_block_international_desc,
                R.string.settings_safety,
                listOf(R.string.settings_international_allowed),
            ),
            basic("MOBILE_NETWORK", emptyList(), R.string.settings_mobile_network, R.string.settings_mobile_network_desc, R.string.settings_safety),
            basic("KEY_TWO_G_CALL_NOTICE", listOf("KEY_TWO_G_CALL_NOTICE"), R.string.settings_two_g_call_notice, R.string.settings_two_g_call_notice_desc, R.string.settings_safety),
            basic("CALL_LOG_ACCESS", emptyList(), R.string.settings_call_log_access, R.string.settings_call_log_access_desc, R.string.settings_safety),
            basic(
                "KEY_EMERGENCY_ALERT_STATUS",
                listOf("KEY_EMERGENCY_ALERT_STATUS"),
                R.string.settings_emergency_alert_status,
                R.string.settings_emergency_alert_status_desc,
                R.string.settings_safety,
            ),
            // Caregiver
            basic(
                "KEY_CALL_TIME_LIMIT",
                listOf("KEY_CALL_TIME_LIMIT", "KEY_CALL_TIME_LIMIT_MINUTES", "KEY_CALL_TIME_LIMIT_SCOPE"),
                R.string.settings_call_time_limit,
                R.string.settings_call_time_limit_desc,
                R.string.settings_caregiver,
                listOf(R.string.settings_call_time_limit_applies_to),
            ),
            basic("KEY_CALL_TIME_LIMIT_STRICT_UNKNOWN", listOf("KEY_CALL_TIME_LIMIT_STRICT_UNKNOWN"), R.string.settings_call_time_limit_strict, R.string.settings_call_time_limit_strict_desc, R.string.settings_caregiver),
            basic("TRUSTED_PERSON", listOf("KEY_TRUSTED_PERSON_NAME", "KEY_TRUSTED_PERSON_NUMBER"), R.string.settings_trusted_person, R.string.trusted_person_desc, R.string.settings_caregiver),
            basic(
                "KEY_OUTGOING_RING_TIMEOUT",
                listOf("KEY_OUTGOING_RING_TIMEOUT", "KEY_OUTGOING_RING_TIMEOUT_SECONDS"),
                R.string.settings_outgoing_ring_timeout,
                R.string.settings_outgoing_ring_timeout_desc,
                R.string.settings_caregiver,
            ),
            basic(
                "KEY_LOCK_SCREEN_CALL",
                listOf("KEY_LOCK_SCREEN_CALL", "KEY_LOCK_SCREEN_CALL_PEOPLE"),
                R.string.settings_lock_screen_call,
                R.string.settings_lock_screen_call_desc,
                R.string.settings_caregiver,
                listOf(R.string.lock_screen_call_title),
            ),
            basic("KEEP_INSTALLED", emptyList(), R.string.settings_keep_installed, R.string.settings_keep_installed_desc, R.string.settings_caregiver),
            basic("KEY_SETTINGS_PIN", listOf("KEY_SETTINGS_PIN"), R.string.settings_pin, null, R.string.settings_caregiver),
            basic("FEATURE_GUIDE", emptyList(), R.string.feature_guide_title, R.string.feature_guide_row_desc, R.string.settings_caregiver),
            // Notifications
            basic("KEY_POST_CALL_SCREEN", listOf("KEY_POST_CALL_SCREEN"), R.string.settings_post_call_screen, R.string.settings_post_call_screen_desc, R.string.settings_notifications),
            // Senior care
            basic("KEY_SENIOR_CARE", listOf("KEY_SENIOR_CARE"), R.string.settings_senior_care_toggle, R.string.settings_senior_care_toggle_desc, R.string.settings_senior_care),
            basic(
                "KEY_SENIOR_RINGER_FLOOR",
                listOf("KEY_SENIOR_RINGER_FLOOR", "KEY_SENIOR_RINGER_FLOOR_PERCENT"),
                R.string.settings_senior_ringer_floor,
                R.string.settings_senior_ringer_floor_desc,
                R.string.settings_senior_care,
            ),
            basic(
                "KEY_SENIOR_ESCALATING_RING",
                listOf("KEY_SENIOR_ESCALATING_RING", "KEY_SENIOR_ESCALATE_AFTER_SECONDS"),
                R.string.settings_senior_escalating_ring,
                R.string.settings_senior_escalating_ring_desc,
                R.string.settings_senior_care,
            ),
            basic(
                "KEY_SENIOR_MISSED_CALL_REMINDERS",
                listOf("KEY_SENIOR_MISSED_CALL_REMINDERS", "KEY_SENIOR_REMINDER_MINUTES"),
                R.string.settings_senior_missed_call_reminders,
                R.string.settings_senior_missed_call_reminders_desc,
                R.string.settings_senior_care,
            ),
            basic("KEY_SENIOR_VARY_REMINDERS", listOf("KEY_SENIOR_VARY_REMINDERS"), R.string.settings_senior_vary_reminders, R.string.settings_senior_vary_reminders_desc, R.string.settings_senior_care),
            basic("KEY_SENIOR_SPOKEN_REMINDER", listOf("KEY_SENIOR_SPOKEN_REMINDER"), R.string.settings_senior_spoken_reminder, R.string.settings_senior_spoken_reminder_desc, R.string.settings_senior_care),
            basic(
                "KEY_SENIOR_REMINDER_RECORDING",
                listOf("KEY_SENIOR_REMINDER_RECORDING"),
                R.string.settings_senior_reminder_recording,
                R.string.settings_senior_reminder_recording_desc,
                R.string.settings_senior_care,
            ),
            basic("KEY_SENIOR_REMINDER_CARD", listOf("KEY_SENIOR_REMINDER_CARD"), R.string.settings_senior_reminder_card, R.string.settings_senior_reminder_card_desc, R.string.settings_senior_care),
            basic(
                "KEY_SENIOR_RECENTS_END_REMINDERS",
                listOf("KEY_SENIOR_RECENTS_END_REMINDERS"),
                R.string.settings_senior_recents_end_reminders,
                R.string.settings_senior_recents_end_reminders_desc,
                R.string.settings_senior_care,
            ),
            basic("KEY_SENIOR_FLASH", listOf("KEY_SENIOR_FLASH"), R.string.settings_senior_flash, R.string.settings_senior_flash_desc, R.string.settings_senior_care),
            basic("KEY_SENIOR_PULSE_SCREEN", listOf("KEY_SENIOR_PULSE_SCREEN"), R.string.settings_senior_pulse_screen, R.string.settings_senior_pulse_screen_desc, R.string.settings_senior_care),
            basic("KEY_SENIOR_SPEAK_CALLER", listOf("KEY_SENIOR_SPEAK_CALLER"), R.string.settings_senior_speak_caller, R.string.settings_senior_speak_caller_desc, R.string.settings_senior_care),
            basic(
                "KEY_SENIOR_ATTENTION_SOUND",
                listOf("KEY_SENIOR_ATTENTION_SOUND", "KEY_SENIOR_ATTENTION_SOUNDS", "KEY_SENIOR_OWN_SOUNDS", "KEY_SENIOR_ATTENTION_ROTATION", "KEY_SENIOR_ATTENTION_SINCE"),
                R.string.settings_senior_attention,
                R.string.settings_senior_attention_desc,
                R.string.settings_senior_care,
                listOf(
                    R.string.settings_senior_attention_twin_bell,
                    R.string.settings_senior_attention_horn,
                    R.string.settings_senior_attention_sonar,
                    R.string.settings_senior_attention_caution_chime,
                    R.string.settings_senior_attention_two_tone,
                    R.string.settings_senior_attention_own_add,
                    R.string.settings_senior_attention_rotation,
                ),
            ),
            basic(
                "KEY_SENIOR_STRONG_VIBRATION",
                listOf("KEY_SENIOR_STRONG_VIBRATION", "KEY_SENIOR_VIBRATION_PATTERN"),
                R.string.settings_senior_strong_vibration,
                R.string.settings_senior_strong_vibration_desc,
                R.string.settings_senior_care,
                listOf(
                    R.string.settings_senior_vibration_pattern,
                    R.string.settings_senior_vibration_long,
                    R.string.settings_senior_vibration_quick,
                    R.string.settings_senior_vibration_sos,
                ),
            ),
            basic(
                "KEY_SENIOR_SOUND_GAIN_DB",
                listOf("KEY_SENIOR_SOUND_GAIN_DB"),
                R.string.settings_senior_sound_gain,
                R.string.settings_senior_sound_gain_desc,
                R.string.settings_senior_care,
                listOf(R.string.feature_guide_sounds_title),
            ),
            basic(
                "KEY_SENIOR_SOUND_SHAPE",
                listOf("KEY_SENIOR_SOUND_SHAPE"),
                R.string.settings_senior_sound_shape,
                null,
                R.string.settings_senior_care,
                listOf(
                    R.string.settings_senior_sound_shape_recorded,
                    R.string.settings_senior_sound_shape_speech,
                    R.string.settings_senior_sound_shape_walls,
                    R.string.settings_senior_sound_shape_soft,
                ),
            ),
            basic(
                "KEY_SENIOR_SPEECH_ENGINE",
                listOf("KEY_SENIOR_SPEECH_ENGINE"),
                R.string.settings_senior_speech_engine,
                null,
                R.string.settings_senior_care,
                listOf(R.string.settings_senior_speech_engine_default, R.string.settings_senior_speech_settings),
            ),
            basic(
                "KEY_SENIOR_SOFTER_AT_NIGHT",
                listOf(
                    "KEY_SENIOR_SOFTER_AT_NIGHT",
                    "KEY_SENIOR_NIGHT_START",
                    "KEY_SENIOR_NIGHT_END",
                    "KEY_SENIOR_NIGHT_CAP_PERCENT",
                    "KEY_SENIOR_NIGHT_TRUSTED_EXEMPT",
                ),
                R.string.settings_senior_night,
                R.string.settings_senior_night_desc,
                R.string.settings_senior_care,
                listOf(R.string.settings_senior_night_cap, R.string.settings_senior_night_trusted),
            ),
            basic("KEY_SENIOR_HIDE_BLOCK_BUTTONS", listOf("KEY_SENIOR_HIDE_BLOCK_BUTTONS"), R.string.settings_senior_hide_block_buttons, R.string.settings_senior_hide_block_buttons_desc, R.string.settings_senior_care),
            basic("KEY_SENIOR_SPEAKER_ON_ANSWER", listOf("KEY_SENIOR_SPEAKER_ON_ANSWER"), R.string.settings_senior_speaker_on_answer, R.string.settings_senior_speaker_on_answer_desc, R.string.settings_senior_care),
            basic(
                "KEY_SENIOR_CALL_VOLUME_FLOOR",
                listOf("KEY_SENIOR_CALL_VOLUME_FLOOR", "KEY_SENIOR_CALL_VOLUME_PERCENT"),
                R.string.settings_senior_call_volume,
                R.string.settings_senior_call_volume_desc,
                R.string.settings_senior_care,
            ),
            basic(
                "RING_TIME",
                emptyList(),
                R.string.settings_ring_time,
                R.string.settings_ring_time_desc,
                R.string.settings_senior_care,
                listOf(R.string.ring_time_longest, R.string.ring_time_stop),
            ),
            // Appearance
            basic("KEY_APP_THEME", listOf("KEY_APP_THEME"), R.string.settings_theme, null, R.string.settings_appearance),
            basic("LANGUAGE", emptyList(), R.string.settings_language, null, R.string.settings_appearance),
            basic("LANGUAGE_FILE", emptyList(), R.string.settings_language_file, null, R.string.settings_appearance),
            basic("KEY_MESSENGER_CALLS_OFF", listOf("KEY_MESSENGER_CALLS_OFF"), R.string.settings_messenger_calls, R.string.settings_messenger_calls_sheet_desc, R.string.settings_appearance),
            // Access status
            advanced(
                "ACCESS_STATUS",
                emptyList(),
                R.string.settings_permissions_access,
                null,
                R.string.settings_permissions_access,
                listOf(R.string.settings_access_calls_messages, R.string.settings_access_call_screening),
            ),
            advanced("RUN_SETUP_AGAIN", emptyList(), R.string.settings_run_setup_again, R.string.settings_run_setup_again_detail, R.string.settings_permissions_access),
            // When a call is blocked
            advanced("KEY_SILENT_VOICEMAIL", listOf("KEY_SILENT_VOICEMAIL"), R.string.settings_silent_voicemail, R.string.settings_silent_voicemail_desc, R.string.settings_when_blocked),
            advanced("KEY_AUTOMUTE_LOW_CONFIDENCE", listOf("KEY_AUTOMUTE_LOW_CONFIDENCE"), R.string.settings_automute_low_confidence, R.string.settings_automute_low_confidence_desc, R.string.settings_when_blocked),
            advanced(
                "KEY_ANSWER_HANG_UP",
                listOf("KEY_ANSWER_HANG_UP", "KEY_HANG_UP_DELAY_SECONDS"),
                R.string.settings_answer_hang_up,
                R.string.settings_answer_hang_up_desc,
                R.string.settings_when_blocked,
                listOf(R.string.settings_hang_up_delay),
            ),
            advanced("KEY_HARD_BLOCK_STYLE", listOf("KEY_HARD_BLOCK_STYLE"), R.string.settings_hard_block_style, null, R.string.settings_when_blocked),
            advanced("KEY_CATEGORY_CALL_ACTIONS", listOf("KEY_CATEGORY_CALL_ACTIONS"), R.string.settings_category_actions, null, R.string.settings_when_blocked),
            // Quiet hours
            advanced(
                "KEY_TIME_BLOCK",
                listOf("KEY_TIME_BLOCK", "KEY_TIME_BLOCK_START", "KEY_TIME_BLOCK_END"),
                R.string.settings_quiet_hours_toggle,
                R.string.settings_quiet_hours_desc,
                R.string.settings_quiet_hours,
                listOf(R.string.settings_time_start, R.string.settings_time_end),
            ),
            // Regulatory prefixes
            regulatory("KEY_REG_SPAIN_400", RegulatoryPrefix.SPAIN_400),
            regulatory("KEY_REG_INDIA_140", RegulatoryPrefix.INDIA_140),
            regulatory("KEY_REG_BRAZIL_0303", RegulatoryPrefix.BRAZIL_0303),
            regulatory("KEY_REG_CHILE_809", RegulatoryPrefix.CHILE_809),
            regulatory("KEY_REG_PERU_500", RegulatoryPrefix.PERU_500),
            regulatory("KEY_REG_ITALY_0844", RegulatoryPrefix.ITALY_0844),
            regulatory("KEY_REG_ITALY_0843", RegulatoryPrefix.ITALY_0843),
            regulatory("KEY_REG_INDIA_1600_ALLOW", RegulatoryPrefix.INDIA_1600),
            regulatory("KEY_REG_INDIA_1601_ALLOW", RegulatoryPrefix.INDIA_1601),
            // Detection engines
            advanced("KEY_STIR_SHAKEN", listOf("KEY_STIR_SHAKEN"), R.string.settings_stir_shaken, R.string.settings_stir_shaken_desc, R.string.settings_detection_engines),
            advanced("KEY_STIR_TRUSTED_ALLOW", listOf("KEY_STIR_TRUSTED_ALLOW"), R.string.settings_stir_trusted_allow, R.string.settings_stir_trusted_allow_desc, R.string.settings_detection_engines),
            advanced(
                "KEY_CONTACT_VERIFY_WARNING",
                listOf("KEY_CONTACT_VERIFY_WARNING"),
                R.string.settings_contact_verify_warning,
                R.string.settings_contact_verify_warning_desc,
                R.string.settings_detection_engines,
            ),
            advanced(
                "KEY_ANSWERED_CALLER_TRUST",
                listOf("KEY_ANSWERED_CALLER_TRUST", "KEY_ANSWERED_CALLER_THRESHOLD", "KEY_ANSWERED_CALLER_WINDOW_DAYS"),
                R.string.settings_answered_caller_trust,
                R.string.settings_answered_caller_trust_desc,
                R.string.settings_detection_engines,
            ),
            advanced(
                "KEY_EMERGENCY_CALLBACK_GRACE",
                listOf("KEY_EMERGENCY_CALLBACK_GRACE", "KEY_EMERGENCY_CALLBACK_WINDOW_MINUTES"),
                R.string.settings_emergency_callback_grace,
                R.string.settings_emergency_callback_grace_desc,
                R.string.settings_detection_engines,
            ),
            advanced("KEY_NEIGHBOR_SPOOF", listOf("KEY_NEIGHBOR_SPOOF"), R.string.settings_neighbor_spoofing, R.string.settings_neighbor_spoofing_desc, R.string.settings_detection_engines),
            advanced("KEY_HEURISTICS", listOf("KEY_HEURISTICS"), R.string.settings_heuristic_analysis, R.string.settings_heuristic_analysis_desc, R.string.settings_detection_engines),
            advanced("KEY_SMS_CONTENT", listOf("KEY_SMS_CONTENT"), R.string.settings_sms_content, R.string.settings_sms_content_desc, R.string.settings_detection_engines),
            advanced("KEY_REMOTE_URL_LOOKUP", listOf("KEY_REMOTE_URL_LOOKUP"), R.string.settings_remote_url_lookup, R.string.settings_remote_url_lookup_desc, R.string.settings_detection_engines),
            advanced("KEY_LIVE_CALLER_ENRICHMENT", listOf("KEY_LIVE_CALLER_ENRICHMENT"), R.string.settings_live_caller_enrichment, R.string.settings_live_caller_enrichment_desc, R.string.settings_detection_engines),
            advanced("KEY_PHONEBLOCK_LOOKUP", listOf("KEY_PHONEBLOCK_LOOKUP"), R.string.settings_phoneblock_lookup, R.string.settings_phoneblock_lookup_desc, R.string.settings_detection_engines),
            // Update lists once sits right under the switch, and only while it's on.
            advanced(
                "KEY_STRICT_OFFLINE",
                listOf("KEY_STRICT_OFFLINE"),
                R.string.settings_strict_offline,
                R.string.settings_strict_offline_desc,
                R.string.settings_detection_engines,
                listOf(R.string.settings_update_lists_once, R.string.settings_update_lists_once_desc),
            ),
            advanced("KEY_SMS_BURST", listOf("KEY_SMS_BURST"), R.string.settings_sms_burst, R.string.settings_sms_burst_desc, R.string.settings_detection_engines),
            advanced("KEY_FREQ_ESCALATION", listOf("KEY_FREQ_ESCALATION", "KEY_FREQ_THRESHOLD"), R.string.settings_repeat_caller, R.string.settings_repeat_caller_search_desc, R.string.settings_detection_engines),
            advanced("KEY_ML_SCORER", listOf("KEY_ML_SCORER"), R.string.settings_ml_scorer, R.string.settings_ml_scorer_desc, R.string.settings_detection_engines),
            advanced(
                "KEY_DB_PREFIX_EXPANSION",
                listOf("KEY_DB_PREFIX_EXPANSION", "KEY_DB_PREFIX_MIN_MATCHES"),
                R.string.settings_db_prefix_expansion,
                R.string.settings_db_prefix_expansion_desc,
                R.string.settings_detection_engines,
            ),
            advanced("KEY_RCS_FILTER", listOf("KEY_RCS_FILTER"), R.string.settings_rcs_filter, R.string.settings_rcs_filter_desc, R.string.settings_detection_engines),
            advanced("KEY_NOTIFICATION_SCREENING_PACKAGES", listOf("KEY_NOTIFICATION_SCREENING_PACKAGES"), R.string.settings_notification_screening_sources, null, R.string.settings_detection_engines),
            advanced("KEY_PUSH_ALERT", listOf("KEY_PUSH_ALERT"), R.string.settings_push_alert, R.string.settings_push_alert_desc, R.string.settings_detection_engines),
            advanced("KEY_PUSH_ALERT_DISABLED", listOf("KEY_PUSH_ALERT_DISABLED"), R.string.settings_push_alert_sources, null, R.string.settings_detection_engines),
            // Meeting mode, power mode, logs
            advanced("KEY_MEETING_MODE", listOf("KEY_MEETING_MODE"), R.string.settings_meeting_mode_toggle, R.string.settings_meeting_mode_desc, R.string.settings_meeting_mode),
            advanced("KEY_MEETING_MODE_APPS", listOf("KEY_MEETING_MODE_APPS"), R.string.settings_meeting_mode_apps, null, R.string.settings_meeting_mode),
            advanced(
                "KEY_MEETING_MODE_CALENDAR",
                listOf("KEY_MEETING_MODE_CALENDAR"),
                R.string.settings_meeting_mode_calendar,
                R.string.settings_meeting_mode_calendar_desc,
                R.string.settings_meeting_mode,
            ),
            advanced("KEY_AGGRESSIVE_MODE", listOf("KEY_AGGRESSIVE_MODE"), R.string.settings_aggressive_blocking, R.string.settings_aggressive_blocking_desc, R.string.settings_power_mode),
            advanced(
                "KEY_AUTO_CLEANUP",
                listOf("KEY_AUTO_CLEANUP", "KEY_CLEANUP_DAYS"),
                R.string.settings_auto_cleanup,
                R.string.settings_auto_cleanup_desc,
                R.string.settings_log_cleanup,
                listOf(R.string.settings_keep_for),
            ),
            advanced("EXPORT_CSV", emptyList(), R.string.settings_export_csv, R.string.settings_export_csv_desc, R.string.settings_export),
            advanced("EXPORT_REDRESS_CSV", emptyList(), R.string.settings_export_redress_csv, R.string.settings_export_redress_csv_desc, R.string.settings_export),
            advanced("EXPORT_RAW_SMS_CSV", emptyList(), R.string.settings_export_raw_sms_csv, R.string.settings_export_raw_sms_csv_desc, R.string.settings_export),
            advanced("BACKUP_RESTORE", emptyList(), R.string.settings_backup_restore, null, R.string.settings_backup_restore),
            // Lists and mirror
            advanced(
                "KEY_EXTERNAL_BLOCKLIST_SUBSCRIPTIONS",
                listOf("KEY_EXTERNAL_BLOCKLIST_SUBSCRIPTIONS"),
                R.string.settings_external_blocklists,
                R.string.settings_external_blocklists_desc,
                R.string.settings_external_blocklists,
                listOf(R.string.settings_external_blocklist_url, R.string.settings_external_blocklist_min_reports),
            ),
            advanced(
                "KEY_FEED_MIRROR_URL",
                listOf("KEY_FEED_MIRROR_URL"),
                R.string.settings_feed_mirror,
                R.string.settings_feed_mirror_desc,
                R.string.settings_feed_mirror,
                listOf(R.string.settings_feed_mirror_url),
            ),
        )
}

/** An entry as this phone shows it, with the folded text it's matched on. */
internal data class SettingsSearchHit(
    val entry: SettingsSearchEntry,
    val title: String,
    val description: String?,
    val path: String,
)

internal object SettingsSearch {
    private val DOTLESS_I = Char(0x0131)
    private val SPACES = Regex("\\s+")

    /** Lower case without accents, so "Contrasena" finds "Contraseña" and "BLOQUEAR" finds "bloquear". */
    fun fold(text: String): String {
        val decomposed = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        val folded = StringBuilder(decomposed.length)
        for (ch in decomposed) {
            if (Character.getType(ch) == Character.NON_SPACING_MARK.toInt()) continue
            folded.append(if (ch == DOTLESS_I) 'i' else ch)
        }
        return folded.toString()
    }

    /**
     * The entries whose title, description, keywords, card or tab hold every
     * word of [query], those with all of it in the title first, then index
     * order. Empty for a blank query.
     */
    fun search(
        query: String,
        resources: Resources,
        entries: List<SettingsSearchEntry> = SettingsSearchIndex.entries,
    ): List<SettingsSearchHit> {
        val words = fold(query).trim().split(SPACES).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return entries
            .mapNotNull { entry ->
                val title = resources.getString(entry.title)
                val description = entry.description?.let(resources::getString)
                val card = resources.getString(entry.card)
                val tab = resources.getString(entry.tab.label)
                val foldedTitle = fold(title)
                val haystack =
                    (listOf(foldedTitle, description.orEmpty(), card, tab) + entry.keywords.map(resources::getString))
                        .joinToString(" ") { fold(it) }
                if (words.all { it in haystack }) {
                    val inTitle = words.all { it in foldedTitle }
                    inTitle to SettingsSearchHit(entry, title, description, resources.getString(R.string.settings_search_path, tab, card))
                } else {
                    null
                }
            }.sortedBy { (inTitle, _) -> if (inTitle) 0 else 1 }
            .map { it.second }
    }
}

/** Where a picked result points: a row's title within its card's title, the switches it waits for (nearest first), and which pick it was. */
internal data class SettingsSearchTarget(
    val title: String,
    val card: String,
    val shownBy: List<String>,
    val id: Long,
)

/** A switch that's there for a pick whose row isn't, by its place in [SettingsSearchTarget.shownBy]. */
internal data class SettingsSearchSwitch(
    val pick: Long,
    val place: Int,
)

/** The pick Settings is showing, shared with the rows and cards below it. */
@Stable
internal class SettingsSearchFocus {
    var target by mutableStateOf<SettingsSearchTarget?>(null)
        private set

    /** The pick a row on screen matched, so its card leaves the scrolling to that row. */
    internal var rowFound by mutableLongStateOf(NOT_FOUND)

    /** The nearest switch there is to light up for a pick whose row is hidden. */
    internal var switchFound by mutableStateOf<SettingsSearchSwitch?>(null)
    private var picks = 0L

    fun show(
        title: String,
        card: String,
        shownBy: List<String> = emptyList(),
    ) {
        target = SettingsSearchTarget(title, card, shownBy, ++picks)
    }

    fun done(id: Long) {
        if (target?.id == id) target = null
    }

    internal companion object {
        const val NOT_FOUND = -1L
    }
}

internal val LocalSettingsSearchFocus = staticCompositionLocalOf<SettingsSearchFocus?> { null }

/** The title of the SettingsCard a row sits in. */
internal val LocalSettingsCardTitle = compositionLocalOf<String?> { null }

/** True on the row or card heading a picked search result lit up, while it's lit. */
internal val SettingsSearchHighlighted = SemanticsPropertyKey<Boolean>("SettingsSearchHighlighted")
private var SemanticsPropertyReceiver.settingsSearchHighlighted by SettingsSearchHighlighted

private const val HIGHLIGHT_HOLD_MS = 1_600L
private const val HIGHLIGHT_FADE_MS = 600
private const val HIGHLIGHT_ALPHA = 0.22f

/** How long a pick stays live; past it, a row composed again doesn't scroll to itself. */
internal const val SETTINGS_SEARCH_TARGET_MS = 4_000L

/**
 * Scrolls a settings row titled [title] into view and lights it up when it's
 * the picked result, or the switch that result is hidden behind. A saved
 * setting arrives a moment after its screen, so a row can be there first and
 * go when its switch turns out to be off: the light then moves to the switch.
 */
@Composable
internal fun Modifier.settingsSearchRow(title: String): Modifier {
    val focus = LocalSettingsSearchFocus.current
    val card = LocalSettingsCardTitle.current
    val target = focus?.target?.takeIf { it.card == card }
    val matched = target != null && target.title == title
    val switch =
        if (target == null || matched) {
            null
        } else {
            target.shownBy
                .indexOf(title)
                .takeIf { it >= 0 }
                ?.let { SettingsSearchSwitch(target.id, it) }
        }
    if (matched) {
        DisposableEffect(target.id) {
            focus.rowFound = target.id
            onDispose { if (focus.rowFound == target.id) focus.rowFound = SettingsSearchFocus.NOT_FOUND }
        }
    } else if (focus != null && switch != null) {
        // Read here so this switch gets another turn when a nearer one goes away.
        val found = focus.switchFound
        DisposableEffect(switch, found) {
            val now = focus.switchFound
            if (now == null || now.pick != switch.pick || now.place > switch.place) focus.switchFound = switch
            onDispose { }
        }
        DisposableEffect(switch) { onDispose { if (focus.switchFound == switch) focus.switchFound = null } }
    }
    val lights = { matched || (switch != null && focus?.rowFound != switch.pick && focus?.switchFound == switch) }
    return searchSpot(if (lights()) target?.id else null, lights)
}

/** A card's heading, lit when the picked result has no row of its own in the card (a field or a chooser). */
@Composable
internal fun Modifier.settingsSearchCard(title: String): Modifier {
    val focus = LocalSettingsSearchFocus.current
    val target = focus?.target
    val mine = target != null && target.card == title && focus.rowFound != target.id && focus.switchFound?.pick != target.id
    return searchSpot(if (mine) target.id else null) { focus?.rowFound != target?.id && focus?.switchFound?.pick != target?.id }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.searchSpot(
    pick: Long?,
    stillMine: () -> Boolean,
): Modifier {
    val requester = remember { BringIntoViewRequester() }
    val glow = remember { Animatable(0f) }
    var lit by remember { mutableStateOf(false) }
    LaunchedEffect(pick) {
        if (pick == null) {
            lit = false
            glow.snapTo(0f)
            return@LaunchedEffect
        }
        // Laid out first, and every row in the card has said whether it matched.
        withFrameNanos { }
        if (!stillMine()) return@LaunchedEffect
        requester.bringIntoView()
        lit = true
        glow.snapTo(1f)
        delay(HIGHLIGHT_HOLD_MS)
        glow.animateTo(0f, tween(HIGHLIGHT_FADE_MS))
        lit = false
    }
    val glowColor = CatGreen
    val highlighted = if (lit) Modifier.semantics { settingsSearchHighlighted = true } else Modifier
    return this
        .bringIntoViewRequester(requester)
        .drawBehind {
            val alpha = glow.value
            if (alpha > 0f) {
                drawRoundRect(glowColor.copy(alpha = HIGHLIGHT_ALPHA * alpha), cornerRadius = CornerRadius(10.dp.toPx()))
            }
        }.then(highlighted)
}

/** The search field at the top of Settings. */
@Composable
internal fun SettingsSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth().testTag(SETTINGS_SEARCH_FIELD_TAG),
        placeholder = { Text(stringResource(R.string.settings_search_hint)) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = CatSubtext) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }, modifier = Modifier.testTag(SETTINGS_SEARCH_CLEAR_TAG)) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.settings_search_clear), tint = CatOverlay)
                }
            }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
    )
}

/** Matches for [query] as a flat list, each with where it sits; a line of text when nothing matches. */
@Composable
internal fun SettingsSearchResults(
    query: String,
    hits: List<SettingsSearchHit>,
    onPick: (SettingsSearchHit) -> Unit,
) {
    if (hits.isEmpty()) {
        Text(
            stringResource(R.string.settings_search_none, query.trim()),
            style = MaterialTheme.typography.bodyMedium,
            color = CatSubtext,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp).testTag(SETTINGS_SEARCH_EMPTY_TAG),
        )
        return
    }
    PremiumCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(vertical = 4.dp)) {
            hits.forEachIndexed { index, hit ->
                if (index > 0) GradientDivider(modifier = Modifier.padding(horizontal = 14.dp))
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { onPick(hit) }
                            .testTag(SETTINGS_SEARCH_RESULT_TAG_PREFIX + hit.entry.id)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(hit.title, style = MaterialTheme.typography.bodyLarge, color = CatText)
                    hit.description?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CatSubtext) }
                    Text(hit.path, style = MaterialTheme.typography.labelSmall, color = CatGreen)
                }
            }
        }
    }
}

internal const val SETTINGS_SEARCH_FIELD_TAG = "settings_search_field"
internal const val SETTINGS_SEARCH_CLEAR_TAG = "settings_search_clear"
internal const val SETTINGS_SEARCH_EMPTY_TAG = "settings_search_empty"
internal const val SETTINGS_SEARCH_RESULT_TAG_PREFIX = "settings_search_result:"
