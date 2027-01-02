package com.sysadmindoc.callshield.service

import android.content.Context
import android.telecom.Call
import android.util.Log
import android.widget.Toast
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy
import com.sysadmindoc.callshield.data.CallerDisplayName
import com.sysadmindoc.callshield.data.EmergencyCallMemory
import com.sysadmindoc.callshield.data.SpamRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The calls on the phone as Telecom hands them to CallShield's in-call
 * service (senior care's SpeakerInCallService), which it binds only once
 * MANAGE_ONGOING_CALLS is allowed (SpeakerAccess). Each call comes with its
 * number, direction and state, which lets CallShield end just the call from a
 * number the user blocks (#59), start a placed call's time limit when it's
 * answered instead of dialed (#53, #59), and hang up a placed call nobody
 * answers (#53). Without that access the phone reports one state for every
 * call, and none of this can be told apart.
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

    /** A placed call that's dialing: the other phone rings, or the network is still connecting it. */
    private val PLACED = setOf(Call.STATE_DIALING, Call.STATE_CONNECTING)
    private val ENDED = setOf(Call.STATE_DISCONNECTING, Call.STATE_DISCONNECTED)
    private const val TAIL_DIGITS = 7

    private val lock = Any()
    private val lines = linkedSetOf<Line>()
    private val answered = mutableSetOf<Line>()

    /** The last digits of incoming calls that came and went since the service connected. */
    private val goneTails = mutableSetOf<String>()
    private val ringTimers = mutableMapOf<Line, Job>()

    /** The last call placed: an older one that rings out isn't offered again while this is still going. */
    private var newestPlaced: Line? = null
    private var connected = false

    private fun mainScope() = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    internal var scope: CoroutineScope = mainScope()

    /** Seconds a placed call may ring before it's hung up, or null while that's off. */
    private val savedRingTimeout: suspend (Context) -> Int? = { context ->
        SpamRepository
            .getInstance(context)
            .callTimeLimitSettings
            .first()
            .takeIf { it.ringTimeout }
            ?.ringTimeoutSeconds
    }

    internal var readRingTimeout: suspend (Context) -> Int? = savedRingTimeout

    /** A notification that opens the dialer with the number again (#53). Dialing stays a tap of the user's. */
    private val callAgainNotification: suspend (Context, String) -> Unit = { context, number ->
        val name =
            withContext(Dispatchers.IO) {
                try {
                    CallerDisplayName.resolve(context, SpamRepository.getInstance(context), number)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Couldn't read the name for an unanswered call", e)
                    null
                }
            }
        NotificationHelper.showCallAgain(context, number, name)
    }

    internal var offerCallAgain: suspend (Context, String) -> Unit = callAgainNotification

    /** The in-call service came up (Telecom binds it while there are calls) or went away. */
    fun connected(isConnected: Boolean) {
        synchronized(lock) {
            connected = isConnected
            if (!isConnected) {
                lines.clear()
                answered.clear()
                goneTails.clear()
                ringTimers.values.forEach { it.cancel() }
                ringTimers.clear()
                newestPlaced = null
            }
        }
    }

    fun added(
        context: Context,
        line: Line,
    ) {
        if (line.outgoing) {
            // A new call is going out, 911 included, so the last one's "Call again" is done with.
            NotificationHelper.cancelCallAgain(context)
            // Android sends no phone state for a second call, so 911 dialed beside another one shows only here.
            EmergencyCallMemory.onPlaced(context, line.number)
            CallTimeLimit.onPlaced(context, line.number)
        }
        synchronized(lock) {
            lines += line
            if (line.outgoing) newestPlaced = line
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
        val state = line.state
        when {
            state == Call.STATE_ACTIVE -> answeredNow(context, line)
            state in ENDED -> synchronized(lock) { ringTimers.remove(line)?.cancel() }
            line.outgoing && state in PLACED -> startRingTimer(context.applicationContext, line)
        }
    }

    fun removed(line: Line) {
        synchronized(lock) {
            lines -= line
            answered -= line
            if (!line.outgoing) goneTails += tailOf(line.number)
            ringTimers.remove(line)?.cancel()
        }
    }

    /**
     * Ends each incoming call from [number], ringing or answered, and no
     * other. The count of calls ended, or null when the calls can't be seen
     * because the in-call service isn't connected. [homes] are the countries
     * this phone is at home in, for a caller the network shows the national way.
     */
    fun endCallsFrom(
        number: String,
        homes: List<String> = emptyList(),
    ): Int? {
        val matching =
            synchronized(lock) {
                if (!connected) return null
                lines.filter { !it.outgoing && !it.emergency && it.state !in ENDED && CallTimeLimitPolicy.sameNumber(it.number, number, homes) }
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

    /**
     * Whether an incoming call from [number] is still up, or null when that
     * can't be told: the in-call service isn't connected, or a call hides its
     * number and none from [number] was ever seen. Compares the last digits only,
     * since Telecom can spell a number with a trunk 0 or 8 where the caller's own
     * has a country code.
     */
    fun incomingUp(number: String): Boolean? {
        val tail = tailOf(number)
        synchronized(lock) {
            if (!connected || tail.isEmpty()) return null
            val (ended, up) = lines.filter { !it.outgoing }.partition { it.state in ENDED }
            return when {
                up.any { tailOf(it.number) == tail } -> true
                tail in goneTails || ended.any { tailOf(it.number) == tail } -> false
                up.any { tailOf(it.number).isEmpty() } -> null
                else -> false
            }
        }
    }

    private fun tailOf(number: String): String = number.filter(Char::isDigit).takeLast(TAIL_DIGITS)

    private fun answeredNow(
        context: Context,
        line: Line,
    ) {
        val first: Boolean
        val alone: Boolean
        synchronized(lock) {
            ringTimers.remove(line)?.cancel()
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

    /** Starts the ring timeout for a placed call, once; it reads the setting when it starts. */
    private fun startRingTimer(
        app: Context,
        line: Line,
    ) {
        // An emergency contact called from the lock screen may take a while to pick up, or have voicemail (#80).
        if (line.emergency || LockScreenCall.placed(app, line.number)) return
        val job =
            synchronized(lock) {
                if (line in answered || line in ringTimers || line !in lines) return
                scope.launch(start = CoroutineStart.LAZY) { hangUpIfUnanswered(app, line) }.also { ringTimers[line] = it }
            }
        job.start()
    }

    private suspend fun hangUpIfUnanswered(
        app: Context,
        line: Line,
    ) {
        val seconds =
            try {
                readRingTimeout(app)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't read the ring timeout", e)
                null
            }
        if (seconds == null) {
            synchronized(lock) { ringTimers.remove(line) }
            return
        }
        delay(seconds * 1_000L)
        val unanswered =
            synchronized(lock) {
                ringTimers.remove(line)
                line in lines && line !in answered && line.state in PLACED
            }
        if (!unanswered) return
        try {
            line.disconnect()
            Toast.makeText(app, R.string.outgoing_ring_timeout_hung_up, Toast.LENGTH_LONG).show()
            Log.i(TAG, "Hung up a placed call nobody answered in $seconds seconds")
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't hang up the unanswered call", e)
            return
        }
        if (line.number.isBlank() || newerCallPlaced(line)) return
        offerCallAgain(app, line.number)
        // Reading the name took a moment, and a call placed in it cleared a notification that wasn't up yet.
        if (newerCallPlaced(line)) NotificationHelper.cancelCallAgain(app)
    }

    private fun newerCallPlaced(line: Line): Boolean =
        synchronized(lock) {
            val newest = newestPlaced
            newest != null && newest !== line && newest.state !in ENDED
        }

    internal fun resetForTests() {
        connected(false)
        scope = mainScope()
        readRingTimeout = savedRingTimeout
        offerCallAgain = callAgainNotification
    }
}
