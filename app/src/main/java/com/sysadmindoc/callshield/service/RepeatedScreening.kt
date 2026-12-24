package com.sysadmindoc.callshield.service

import android.os.SystemClock
import android.util.Log

/**
 * Remembers each call being screened, so that when Android asks about one
 * twice the second ask gets the first one's answer instead of a second check.
 *
 * A repeat that comes before the answer leaves its responder here and returns,
 * so no thread waits and it's answered in the same moment as the first.
 */
internal class RepeatedScreening<T : Any>(
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private class Ask<T>(
        val startedAt: Long,
    ) {
        var answer: T? = null
        val waiting = mutableListOf<(T) -> Unit>()
    }

    private val asks = mutableMapOf<String, Ask<T>>()

    /**
     * True when [call] was already asked about, in which case [respond] gets the
     * first ask's answer, now or once there is one. False means this is the first
     * ask: screen it, then say what it got with [answered]. A null [call] can't be
     * told apart from others and is always a first ask.
     */
    fun joins(
        call: String?,
        respond: (T) -> Unit,
    ): Boolean {
        if (call == null) return false
        val answer =
            synchronized(asks) {
                val now = clock()
                asks.values.removeAll { now - it.startedAt > REMEMBER_MS }
                val first = asks[call]
                if (first == null) {
                    asks[call] = Ask(now)
                    return false
                }
                if (first.answer == null) first.waiting += respond
                first.answer
            }
        if (answer != null) respond(answer)
        return true
    }

    /** Gives [response], the first ask's answer to [call], to every repeat waiting for it. */
    fun answered(
        call: String?,
        response: T,
    ) {
        val waiting =
            synchronized(asks) {
                val first = asks[call] ?: return
                first.answer = response
                first.waiting.toList().also { first.waiting.clear() }
            }
        waiting.forEach { respond ->
            try {
                respond(response)
            } catch (e: RuntimeException) {
                // Its binding is gone. The others still get their answer.
                Log.w(TAG, "Couldn't answer a repeated ask", e)
            }
        }
    }

    companion object {
        private const val TAG = "RepeatedScreening"

        /** Longer than the five seconds Telecom waits for an answer, and far shorter than any redial. */
        internal const val REMEMBER_MS = 10_000L
    }
}
