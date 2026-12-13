package com.sysadmindoc.callshield.service

import android.telecom.Call
import android.util.Log
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy

/**
 * The calls on the phone as Telecom hands them to CallShield's in-call
 * service (senior care's SpeakerInCallService), which it binds only once
 * MANAGE_ONGOING_CALLS is allowed (SpeakerAccess). Each call comes with its
 * number, direction and state, so CallShield can end just the call from a
 * number the user blocks (#59). Without that access the phone reports one
 * state for every call, and calls can't be told apart.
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
    private var connected = false

    /** The in-call service came up (Telecom binds it while there are calls) or went away. */
    fun connected(isConnected: Boolean) {
        synchronized(lock) {
            connected = isConnected
            if (!isConnected) lines.clear()
        }
    }

    fun added(line: Line) {
        synchronized(lock) { lines += line }
    }

    fun removed(line: Line) {
        synchronized(lock) { lines -= line }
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

    internal fun resetForTests() {
        connected(false)
    }
}
