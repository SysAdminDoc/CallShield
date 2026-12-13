package com.sysadmindoc.callshield.service.senior

import android.provider.CallLog

/** A missed call a reminder repeats. [missedAt] is wall-clock time, from the call log. */
internal data class MissedCall(
    val number: String,
    val name: String,
    val missedAt: Long,
)

/** The bookkeeping behind missed-call reminders, free of Android so it can be tested on its own. */
internal object ReminderBook {
    /** Reminders for one call stop after an hour. */
    const val CAP_MS = 60 * 60_000L
    const val MAX_CALLS = 5
    const val MINUTE_MS = 60_000L
    private const val MATCH_DIGITS = 10
    private const val SPOKEN_DIGITS = 4
    private val FIELD = Char(0x1F)
    private val RECORD = Char(0x1E)

    /** A newer missed call from the same number replaces the older one. */
    fun add(
        calls: List<MissedCall>,
        call: MissedCall,
    ): List<MissedCall> =
        (calls.filterNot { sameNumber(it.number, call.number) } + call)
            .sortedBy { it.missedAt }
            .takeLast(MAX_CALLS)

    fun remove(
        calls: List<MissedCall>,
        number: String,
    ): List<MissedCall> = calls.filterNot { sameNumber(it.number, number) }

    /** The calls still to remind about: inside the hour, with their notification still up. */
    fun stillDue(
        calls: List<MissedCall>,
        now: Long,
        shown: (MissedCall) -> Boolean,
    ): List<MissedCall> = calls.filter { now - it.missedAt < CAP_MS && shown(it) }

    /** When the next reminder goes off, or null when none of [calls] would still be inside its hour. */
    fun nextAlarmAt(
        calls: List<MissedCall>,
        now: Long,
        intervalMinutes: Int,
    ): Long? {
        val next = now + intervalMinutes.coerceAtLeast(1) * MINUTE_MS
        return next.takeIf { calls.any { next - it.missedAt < CAP_MS } }
    }

    fun notificationId(number: String): Int = ("senior-missed:" + digits(number)).hashCode() and Int.MAX_VALUE

    /**
     * How the spoken reminder names a caller with no name (#70), whose [name] is
     * only the number written out: its last four digits in two pairs, "45 89",
     * never the whole number. Null for a real name, or a number too short to cut.
     */
    fun spokenEnding(
        name: String,
        number: String,
    ): String? {
        if (name.any { it.isLetter() } || name.none { it.isDigit() }) return null
        val last = number.filter { it in '0'..'9' }.takeLast(SPOKEN_DIGITS)
        if (last.length < SPOKEN_DIGITS) return null
        return last.take(2) + " " + last.drop(2)
    }

    fun encode(calls: List<MissedCall>): String =
        calls.joinToString(RECORD.toString()) { call ->
            listOf(call.number, call.name, call.missedAt.toString()).joinToString(FIELD.toString()) { field ->
                field.replace(FIELD, ' ').replace(RECORD, ' ')
            }
        }

    fun decode(text: String?): List<MissedCall> =
        text
            .orEmpty()
            .split(RECORD)
            .mapNotNull { record ->
                val fields = record.split(FIELD)
                val missedAt = fields.getOrNull(2)?.toLongOrNull() ?: return@mapNotNull null
                MissedCall(fields[0], fields[1], missedAt).takeIf { it.number.isNotBlank() }
            }

    private fun digits(number: String): String = number.filter { it in '0'..'9' }.takeLast(MATCH_DIGITS)

    private fun sameNumber(
        a: String,
        b: String,
    ): Boolean = digits(a).ifEmpty { a } == digits(b).ifEmpty { b }
}

/** Missed calls in the call log, read after each call ends. */
internal object MissedCallFinder {
    /** How far back a missed call still gets a reminder when it's first seen. */
    const val LOOKBACK_MS = 3 * 60_000L

    data class Row(
        val number: String,
        val date: Long,
        val type: Int,
        val cachedName: String?,
    )

    /** The missed calls among [rows] newer than [since] and recent enough to remind about, oldest first. */
    fun newMissed(
        rows: List<Row>,
        since: Long,
        now: Long,
    ): List<Row> =
        rows
            .filter { it.type == CallLog.Calls.MISSED_TYPE && it.date > since && now - it.date <= LOOKBACK_MS && it.number.isNotBlank() }
            .sortedBy { it.date }
}
