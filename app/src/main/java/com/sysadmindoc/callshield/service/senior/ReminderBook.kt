package com.sysadmindoc.callshield.service.senior

import android.provider.CallLog
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy
import com.sysadmindoc.callshield.data.MISSED_AS_UNWANTED
import kotlin.random.Random

/**
 * A caller whose missed call a reminder repeats. [missedAt] is wall-clock time,
 * from the call log; [count] is how many of their calls it stands for. [seen]
 * is set once the phone was unlocked: it makes no more sound, but its notice
 * and card stay until the call is dealt with.
 */
internal data class MissedCall(
    val number: String,
    val name: String,
    val missedAt: Long,
    val count: Int = 1,
    val seen: Boolean = false,
)

/** The bookkeeping behind missed-call reminders, free of Android so it can be tested on its own. */
internal object ReminderBook {
    /** Reminders for one call stop after an hour. */
    const val CAP_MS = 60 * 60_000L

    /** Callers kept, far more than ring unanswered in an hour. */
    const val MAX_CALLS = 20
    const val MINUTE_MS = 60_000L

    /** How far a varied gap strays from the interval, and the shortest one there is. */
    const val MIN_VARY = 0.75
    const val MAX_VARY = 1.5
    const val MIN_GAP_MS = 45_000L
    private const val MATCH_DIGITS = 10
    private const val SPOKEN_DIGITS = 4
    private const val SEEN = "seen"
    private val FIELD = Char(0x1F)
    private val RECORD = Char(0x1E)

    /** A newer missed call from the same number replaces the older one and counts both, unless the older one was seen. */
    fun add(
        calls: List<MissedCall>,
        call: MissedCall,
        same: (String, String) -> Boolean = ::sameNumber,
    ): List<MissedCall> {
        val (earlier, others) = calls.partition { same(it.number, call.number) }
        return (others + call.copy(count = call.count + earlier.filterNot { it.seen }.sumOf { it.count }))
            .sortedBy { it.missedAt }
            .takeLast(MAX_CALLS)
    }

    fun remove(
        calls: List<MissedCall>,
        number: String,
        same: (String, String) -> Boolean = ::sameNumber,
    ): List<MissedCall> = calls.filterNot { same(it.number, number) }

    /** [calls] without the ones a later call to or from their number has dealt with (#78). */
    fun unsettled(
        calls: List<MissedCall>,
        later: List<MissedCallFinder.Row>,
        same: (String, String) -> Boolean = ::sameNumber,
    ): List<MissedCall> =
        calls.filterNot { call ->
            later.any { row -> row.type in MissedCallFinder.TALKED_TYPES && row.date > call.missedAt && same(row.number, call.number) }
        }

    /** The calls still to remind about: not seen, inside the hour, with their notification still up. */
    fun stillDue(
        calls: List<MissedCall>,
        now: Long,
        shown: (MissedCall) -> Boolean,
    ): List<MissedCall> = calls.filter { !it.seen && now - it.missedAt < CAP_MS && shown(it) }

    /**
     * When the next reminder goes off, or null when none of [calls] would still
     * be inside its hour. With [vary] the gap is a little different each time
     * (#53), so the chime doesn't turn into a beat people stop hearing.
     */
    fun nextAlarmAt(
        calls: List<MissedCall>,
        now: Long,
        intervalMinutes: Int,
        vary: Random? = null,
    ): Long? {
        val interval = intervalMinutes.coerceAtLeast(1) * MINUTE_MS
        val next = now + if (vary == null) interval else variedGap(interval, vary)
        return next.takeIf { calls.any { !it.seen && next - it.missedAt < CAP_MS } }
    }

    private fun variedGap(
        interval: Long,
        random: Random,
    ): Long = (interval * random.nextDouble(MIN_VARY, MAX_VARY)).toLong().coerceAtLeast(MIN_GAP_MS)

    /** Whole minutes since [missedAt], and 0 for a clock that was set back since. */
    fun minutesAgo(
        missedAt: Long,
        now: Long,
    ): Int = ((now - missedAt) / MINUTE_MS).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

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
            listOf(call.number, call.name, call.missedAt.toString(), call.count.toString(), if (call.seen) SEEN else "").joinToString(FIELD.toString()) { field ->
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
                // Reminders stored before the count was kept have none.
                val count = fields.getOrNull(3)?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                MissedCall(fields[0], fields[1], missedAt, count, seen = fields.getOrNull(4) == SEEN).takeIf { it.number.isNotBlank() }
            }

    private fun digits(number: String): String = number.filter { it in '0'..'9' }.takeLast(MATCH_DIGITS)

    /** [CallTimeLimitPolicy.sameNumber], and two callers with no digits at all (an internet address) are compared as text. */
    fun sameNumber(
        a: String,
        b: String,
        homes: List<String> = emptyList(),
    ): Boolean = if (digits(a).isEmpty() && digits(b).isEmpty()) a == b else CallTimeLimitPolicy.sameNumber(a, b, homes)
}

/** Missed calls in the call log, read after each call ends. */
internal object MissedCallFinder {
    /** How far back a missed call still gets a reminder when it's first seen. */
    const val LOOKBACK_MS = 3 * 60_000L

    /** Rows that mean the two of them have been in touch: the phone called, or the call was picked up here or on another device. */
    val TALKED_TYPES = setOf(CallLog.Calls.OUTGOING_TYPE, CallLog.Calls.INCOMING_TYPE, CallLog.Calls.ANSWERED_EXTERNALLY_TYPE)

    /** [date] is when the call came in, [missedReason] the phone's own reasons for a missed one, from Android 12 on. */
    data class Row(
        val number: String,
        val date: Long,
        val type: Int,
        val cachedName: String?,
        val durationSeconds: Long = 0,
        val missedReason: Long = 0,
    ) {
        val endedAt: Long get() = date + durationSeconds * 1000
    }

    /**
     * The earliest call to look at. With [lastBusy] ending in the last three
     * minutes that's its start, since a call waiting can go unanswered long
     * before the other call is over, but never further back than reminders last.
     */
    fun lookBackTo(
        lastBusy: LongRange?,
        now: Long,
    ): Long {
        val usual = now - LOOKBACK_MS
        if (lastBusy == null || lastBusy.last !in usual..now) return usual
        return lastBusy.first.coerceIn(now - ReminderBook.CAP_MS, usual)
    }

    /** The missed calls among [rows] newer than [since], oldest first. One turned away as unwanted is no one to call back. */
    fun newMissed(
        rows: List<Row>,
        since: Long,
    ): List<Row> =
        rows
            .filter { it.type == CallLog.Calls.MISSED_TYPE && it.date > since && it.number.isNotBlank() && it.missedReason and MISSED_AS_UNWANTED == 0L }
            .sortedBy { it.date }
}
