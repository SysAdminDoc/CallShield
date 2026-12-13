package com.sysadmindoc.callshield.service

import android.content.Context
import android.telecom.Call
import android.util.Log
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy

/**
 * The calls on the phone as Telecom hands them to CallShield's in-call
 * service (senior care's SpeakerInCallService), which it binds only once
 * MANAGE_ONGOING_CALLS is allowed (SpeakerAccess). Each call comes with its
 * number, direction and state, which lets CallShield end just the call from a
 * number the user blocks (#59) and start a placed call's time limit when it's
 * answered instead of dialed (#53, #59). Without that access the phone
 * reports one state for every call, and calls can't be told apart.
 */
internal object LiveCalls {
    /** One call. The service wraps a Telecom [Call]; tests bring their own. */
    interface Line {
        val number: String
        val outgoing: Boolean

        /** A Call.STATE_ value. */
        val state: Int

        /** An emergency number, which CallShield never hangs up. */
        val emergency: Boolean

        fun reject()

        fun disconnect()
    }

    private const val TAG = "LiveCalls"

    private val ENDED = setOf(Call.STATE_DISCONNECTING, Call.STATE_DISCONNECTED)

    private val lock = Any()
    private val lines = linkedSetOf<Line>()
    private val answered = mutableSetOf<Line>()
    private var connected = false

    /** The in-call service came up (Telecom binds it while there are calls) or went away. */
    fun connected(isConnected: Boolean) {
        synchronized(lock) {
            connected = isConnected
            if (!isConnected) {
                lines.clear()
                answered.clear()
            }
        }
    }

    fun added(
        context: Context,
        line: Line,
    ) {
        synchronized(lock) {
            lines += line
            // Already up when the service came: when it was answered isn't known, so the start stays.
            if (line.state == Call.STATE_ACTIVE) {
                answered += line
                return
            }
        }
        stateChanged(context, line)
    }

    /** Telecom reported a new state for [line]. */
    fun stateChanged(
        context: Context,
        line: Line,
    ) {
        if (line.state == Call.STATE_ACTIVE) answeredNow(context, line)
    }

    fun removed(line: Line) {
        synchronized(lock) {
            lines -= line
            answered -= line
        }
    }

    /**
     * Ends each incoming call from [number], ringing or answered, and no
     * other. The count of calls ended, or null when the calls can't be seen
     * because the in-call service isn't connected.
     */
    fun endCallsFrom(number: String): Int? {
        val matching =
            synchronized(lock) {
                if (!connected) return null
                lines.filter { !it.outgoing && !it.emergency && it.state !in ENDED && CallTimeLimitPolicy.sameNumber(it.number, number) }
            }
        var ended = 0
        for (line in matching) {
            try {
                if (line.state == Call.STATE_RINGING) line.reject() else line.disconnect()
                ended++
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't end the blocked number's call", e)
            }
        }
        return ended
    }

    private fun answeredNow(
        context: Context,
        line: Line,
    ) {
        val first: Boolean
        val alone: Boolean
        synchronized(lock) {
            if (line !in lines) return
            first = answered.add(line)
            alone = lines.count { it.state !in ENDED } == 1
        }
        // With another call up or on hold the limit runs from that one, so only a call on its own moves it.
        if (first && line.outgoing && alone) {
            try {
                CallTimeLimit.onOutgoingAnswered(context.applicationContext)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't move the time limit to the answer", e)
            }
        }
    }

    internal fun resetForTests() {
        connected(false)
    }
}
