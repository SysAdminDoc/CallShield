package com.sysadmindoc.callshield.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.SharedPreferences
import android.telephony.TelephonyManager
import android.util.Log
import com.sysadmindoc.callshield.data.CallRingTimes
import com.sysadmindoc.callshield.data.CallRingTimes.State
import com.sysadmindoc.callshield.data.CallRingTimes.Transition
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The phone-state changes Recent uses for each call's ring time (see
 * data/CallRingTimes): when the phone rang, went off hook and went idle, with
 * the last digits of the number when the broadcast had one.
 *
 * The PHONE_STATE receiver hands each change over with the time it arrived;
 * the write happens on one background thread, in the order the broadcasts
 * came, and keeps at most [MAX_CHANGES] changes from the last 30 days in
 * private SharedPreferences, which no backup includes.
 */
object CallTimingLog {
    private const val TAG = "CallTimingLog"
    private const val PREFS = "call_timing"
    private const val KEY_CHANGES = "changes"
    private const val MAX_CHANGES = 600
    private const val KEEP_MS = 30L * 24 * 60 * 60 * 1000

    /** Each state arrives twice for an app that reads the call log, once with the number and once without. */
    private const val DUPLICATE_MS = 5_000L

    internal var clock: () -> Long = System::currentTimeMillis

    /** One thread, so changes are written in the order they came; it stops when there's nothing to do. */
    internal var executor: Executor =
        ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
            Thread(task, "CallTimingLog").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }

    private val lock = Any()

    /**
     * Notes a PHONE_STATE broadcast. Only reads the clock here; [goAsync] is the
     * receiver's, taken only for a state worth writing, and gives null when another
     * part of the receiver already holds the broadcast open.
     */
    fun onPhoneState(
        context: Context,
        state: String?,
        number: String?,
        goAsync: () -> BroadcastReceiver.PendingResult?,
    ) {
        val parsed =
            when (state) {
                TelephonyManager.EXTRA_STATE_RINGING -> State.RINGING
                TelephonyManager.EXTRA_STATE_OFFHOOK -> State.OFFHOOK
                TelephonyManager.EXTRA_STATE_IDLE -> State.IDLE
                else -> return
            }
        val change = Transition(parsed, clock(), CallRingTimes.digitsOf(number))
        val app = context.applicationContext
        val pending = goAsync()
        try {
            executor.execute {
                try {
                    record(app, change)
                    if (parsed == State.RINGING && !number.isNullOrEmpty()) UncheckedCalls.onRing(app, number, change.at)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Couldn't note the call state", e)
                } finally {
                    pending?.finish()
                }
            }
        } catch (e: RejectedExecutionException) {
            Log.w(TAG, "Couldn't note the call state", e)
            pending?.finish()
        }
    }

    /** Every change kept, oldest first. Reads private storage, so call it off the main thread. */
    fun read(context: Context): List<Transition> =
        try {
            decode(prefs(context).getString(KEY_CHANGES, null))
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't read the call states", e)
            emptyList()
        }

    internal fun resetForTests(context: Context) {
        synchronized(lock) { prefs(context).edit().clear().commit() }
    }

    private fun record(
        context: Context,
        change: Transition,
    ) {
        synchronized(lock) {
            val prefs = prefs(context)
            val changes = decode(prefs.getString(KEY_CHANGES, null)).toMutableList()
            val last = changes.lastOrNull()
            if (last != null && last.state == change.state && change.at - last.at in 0..DUPLICATE_MS) {
                // The same change again: it only adds the number if the first copy lacked it.
                if (last.digits.isNotEmpty() || change.digits.isEmpty()) return
                changes[changes.lastIndex] = last.copy(digits = change.digits)
            } else {
                changes += change
            }
            val kept = changes.filter { it.at > change.at - KEEP_MS }.takeLast(MAX_CHANGES)
            // A failed write keeps the change in memory, and the next one writes it again.
            if (!prefs.edit().putString(KEY_CHANGES, encode(kept)).commit()) Log.w(TAG, "Couldn't save the call states")
        }
    }

    private fun prefs(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** "R1765000000000:5550111,I1765000021000:" for a ring and the idle after it. */
    private fun encode(changes: List<Transition>): String =
        changes.joinToString(",") { change ->
            val code =
                when (change.state) {
                    State.RINGING -> 'R'
                    State.OFFHOOK -> 'O'
                    State.IDLE -> 'I'
                }
            "$code${change.at}:${change.digits}"
        }

    private fun decode(stored: String?): List<Transition> {
        if (stored.isNullOrEmpty()) return emptyList()
        return stored.split(',').mapNotNull { entry ->
            val state =
                when (entry.firstOrNull()) {
                    'R' -> State.RINGING
                    'O' -> State.OFFHOOK
                    'I' -> State.IDLE
                    else -> return@mapNotNull null
                }
            val colon = entry.indexOf(':')
            if (colon < 0) return@mapNotNull null
            val at = entry.substring(1, colon).toLongOrNull() ?: return@mapNotNull null
            Transition(state, at, CallRingTimes.digitsOf(entry.substring(colon + 1)))
        }
    }
}
