package com.sysadmindoc.callshield.data

import android.provider.CallLog
import com.sysadmindoc.callshield.util.filterAsciiDigitsLast
import kotlin.math.abs

/**
 * How long each call in the phone's call log rang, from the phone-state changes
 * CallShield noted as they happened (service/CallTimingLog).
 *
 * Telecom writes a call's row once it ends. DATE is when the call was created,
 * which is when an incoming call arrived or dialing began, and DURATION is the
 * connected time cut down to whole seconds. Nothing in the row says when the
 * call was answered or ended, so:
 * - an incoming call rang from RINGING to the change after it: OFFHOOK when it
 *   was answered, IDLE when it was missed or declined, or OFFHOOK again for a
 *   waiting call taken or turned down during another call;
 * - an outgoing call has no ringing state, so it rang for DATE to IDLE less the
 *   talk time, which is only clear when nothing else happened on the line.
 * A row with no change to match gets null, and the screen shows nothing for it
 * rather than a guess.
 */
object CallRingTimes {
    enum class State { RINGING, OFFHOOK, IDLE }

    /** One PHONE_STATE change: when it came (wall clock) and the number's last digits, or "" when it had none. */
    data class Transition(
        val state: State,
        val at: Long,
        val digits: String = "",
    )

    /** What matching needs from a call log row. */
    data class LoggedCall(
        val number: String,
        val type: Int,
        val date: Long,
        val durationSeconds: Int,
    )

    /** Enough of a number to tell two callers apart, whatever form each side spells it in. */
    const val NUMBER_DIGITS = 7

    /** A change can come a little before the row's DATE... */
    private const val EARLY_MS = 2_000L

    /**
     * ...and some time after it: screening and the other call filters run before an
     * incoming call rings, and the broadcast may wait for this app's process to start.
     */
    private const val LATE_MS = 15_000L

    /** A ring longer than this means a change went missing, such as the phone restarting mid-call. */
    private const val MAX_RING_MS = 5L * 60 * 1000

    /** DURATION drops the part second, so a connected call ran half a second longer on average. */
    private const val TRUNCATED_HALF_SECOND_MS = 500L

    fun digitsOf(number: String?): String = filterAsciiDigitsLast(number.orEmpty(), NUMBER_DIGITS)

    /** Seconds each call rang, in the order given, or null where it can't be told. */
    fun ringSeconds(
        calls: List<LoggedCall>,
        changes: List<Transition>,
    ): List<Int?> {
        val sorted = changes.sortedBy { it.at }
        val used = BooleanArray(sorted.size)
        val result = arrayOfNulls<Int>(calls.size)
        // Oldest first, so a call can't take the ring of the one after it.
        for (index in calls.indices.sortedBy { calls[it].date }) {
            val call = calls[index]
            result[index] =
                when (call.type) {
                    CallLog.Calls.INCOMING_TYPE,
                    CallLog.Calls.MISSED_TYPE,
                    CallLog.Calls.REJECTED_TYPE,
                    CallLog.Calls.ANSWERED_EXTERNALLY_TYPE,
                    -> incomingRing(call, sorted, used)

                    CallLog.Calls.OUTGOING_TYPE -> outgoingRing(call, sorted, used)

                    // A blocked call never rings, and a voicemail isn't a call.
                    else -> null
                }
        }
        return result.toList()
    }

    /**
     * When the phone was last busy: from the first ring or dialing to the change
     * back to idle, with any call waiting in between. Null while a call is up.
     */
    fun lastBusy(changes: List<Transition>): LongRange? {
        val sorted = changes.sortedBy { it.at }
        val end = sorted.lastOrNull()?.takeIf { it.state == State.IDLE } ?: return null
        val start = sorted.dropLast(1).takeLastWhile { it.state != State.IDLE }.firstOrNull() ?: return null
        return start.at..end.at
    }

    private fun incomingRing(
        call: LoggedCall,
        sorted: List<Transition>,
        used: BooleanArray,
    ): Int? {
        val start = closest(call, sorted, used) { sorted[it].state == State.RINGING } ?: return null
        used[start] = true
        val end = sorted.getOrNull(start + 1) ?: return null
        if (end.state == State.RINGING) return null
        // An answered call went off hook here; going idle instead means the changes don't fit it.
        if (call.type == CallLog.Calls.INCOMING_TYPE && end.state != State.OFFHOOK) return null
        return wholeSeconds(end.at - sorted[start].at)
    }

    private fun outgoingRing(
        call: LoggedCall,
        sorted: List<Transition>,
        used: BooleanArray,
    ): Int? {
        // Dialing from an idle phone; a call placed during another one never changes the state.
        val start =
            closest(call, sorted, used) {
                sorted[it].state == State.OFFHOOK && (it == 0 || sorted[it - 1].state == State.IDLE)
            } ?: return null
        used[start] = true
        val end = sorted.getOrNull(start + 1)?.takeIf { it.state == State.IDLE } ?: return null
        val talkMs = call.durationSeconds * 1000L + if (call.durationSeconds > 0) TRUNCATED_HALF_SECOND_MS else 0L
        return wholeSeconds(end.at - call.date - talkMs)
    }

    /** The unused change nearest the row's DATE, preferring one with the same number; one with another number never fits. */
    private inline fun closest(
        call: LoggedCall,
        sorted: List<Transition>,
        used: BooleanArray,
        fits: (Int) -> Boolean,
    ): Int? {
        val digits = digitsOf(call.number)
        var best = -1
        var bestRank = Long.MAX_VALUE
        for (index in sorted.indices) {
            val change = sorted[index]
            if (used[index] || change.at < call.date - EARLY_MS || change.at > call.date + LATE_MS || !fits(index)) continue
            val numbered = digits.isNotEmpty() && change.digits.isNotEmpty()
            if (numbered && change.digits != digits) continue
            val rank = abs(change.at - call.date) + if (numbered) 0L else EARLY_MS + LATE_MS
            if (rank < bestRank) {
                best = index
                bestRank = rank
            }
        }
        return best.takeIf { it >= 0 }
    }

    /** Rounded to the second; a ring under a second still counts as one. */
    private fun wholeSeconds(ms: Long): Int? = if (ms <= 0 || ms > MAX_RING_MS) null else ((ms + 500) / 1000).coerceAtLeast(1).toInt()
}
