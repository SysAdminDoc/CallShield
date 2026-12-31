package com.sysadmindoc.callshield.data.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.sysadmindoc.callshield.data.SmsTextNormalizer
import com.sysadmindoc.callshield.data.TimeSchedule
import java.util.Calendar

/**
 * Custom SMS keyword blocking rules.
 * Messages containing any enabled keyword will be blocked.
 *
 * A7 (v8→v9): carries an optional schedule. `scheduleDays == 0` means
 * "always active". See [com.sysadmindoc.callshield.data.TimeSchedule].
 *
 * [ignoreAccents] (v28) also matches the message and the keyword with their
 * accents gone, so "alfândega" catches "alfandega" and the other way round.
 */
@Entity(
    tableName = "sms_keyword_rules",
    indices = [Index(value = ["keyword"], unique = true)],
)
data class SmsKeywordRule(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val keyword: String,
    val caseSensitive: Boolean = false,
    val description: String = "",
    val enabled: Boolean = true,
    val scheduleDays: Int = 0,
    val scheduleStartHour: Int = 0,
    val scheduleEndHour: Int = 0,
    val ignoreAccents: Boolean = false,
) {
    val schedule: TimeSchedule
        get() = TimeSchedule(scheduleDays, scheduleStartHour, scheduleEndHour)

    /**
     * Schedule-aware match. Callers on the hot path should prefer this —
     * skips the case-fold + substring scan when the rule is inactive.
     */
    fun matchesNow(
        text: String,
        calendar: Calendar = Calendar.getInstance(),
        foldedText: String = SmsTextNormalizer.fold(text),
        unaccentedText: () -> String = { SmsTextNormalizer.foldAccents(foldedText) },
    ): Boolean {
        if (!schedule.isActiveAt(calendar)) return false
        return matches(text, foldedText, unaccentedText)
    }

    /**
     * Matches the message as written, or with fullwidth, invisible and
     * look-alike characters undone on both sides ([SmsTextNormalizer]).
     * Checkers fold the message once and pass [foldedText] to every rule.
     * [unaccentedText] is that text without accents; it's asked for only when
     * [ignoreAccents] is on and nothing matched before, so a checker can hand
     * every rule the same one and work it out at most once.
     */
    fun matches(
        text: String,
        foldedText: String = SmsTextNormalizer.fold(text),
        unaccentedText: () -> String = { SmsTextNormalizer.foldAccents(foldedText) },
    ): Boolean {
        val normalizedKeyword = keyword.trim()
        if (!enabled || normalizedKeyword.isBlank()) return false
        val foldedKeyword = SmsTextNormalizer.fold(normalizedKeyword)
        // A keyword of invisible characters folds to nothing, and every message contains nothing.
        if (foldedKeyword.isBlank()) return false
        if (text.hasKeyword(normalizedKeyword) || foldedText.hasKeyword(foldedKeyword)) return true
        if (!ignoreAccents) return false
        val unaccentedKeyword = SmsTextNormalizer.foldAccents(foldedKeyword)
        return unaccentedKeyword.isNotBlank() && unaccentedText().hasKeyword(unaccentedKeyword)
    }

    private fun String.hasKeyword(keyword: String): Boolean = if (caseSensitive) contains(keyword) else lowercase().contains(keyword.lowercase())

    companion object {
        /**
         * Two keywords with the same key are one entry in the list, so a preset
         * or an import leaves the rule that's there alone. Accents do count: the
         * rule there may take them as written, and a second one that catches the
         * same texts does no harm.
         */
        fun listKey(keyword: String): String = keyword.trim().lowercase()
    }
}
