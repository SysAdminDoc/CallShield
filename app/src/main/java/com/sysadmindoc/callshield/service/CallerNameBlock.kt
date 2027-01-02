package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Notification
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.datastore.preferences.core.Preferences
import com.sysadmindoc.callshield.data.RegionRules
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.service.senior.SeniorVoipCalls
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Blocked caller names (Settings, Region & caller-name rules).
 *
 * Android gives a screening app no name: `callerDisplayName` is null in
 * onScreenCall on Android 10 to 17. The phone app shows the name on its own
 * notification once the phone rings, so a call the checks let through with no
 * allow rule behind it waits here, and [RcsNotificationListener] passes that
 * notification on. A name that matches ends the call with [BlockedCallEnder],
 * which never touches another one. The notification doesn't say which number
 * rings, and a second caller is screened while the first still rings, so every
 * waiting call is tried and only the one ringing ends.
 */
internal object CallerNameBlock {
    const val MATCH_SOURCE = "caller_name"

    /** What reading the ringing number and ending its call takes, the same three as Answer and hang up. */
    val PERMISSIONS = listOf(Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG)

    private const val TAG = "CallerNameBlock"

    /** Held by the maker's own call screens. Samsung's is a separate app from the default phone app. */
    private const val IN_CALL_PERMISSION = "android.permission.CONTROL_INCALL_EXPERIENCE"

    /** Longer than a network lets a phone ring. */
    private const val RINGING_MS = 90_000L

    /** The ringing broadcast that names the number can trail the notification by a few seconds. */
    private const val END_ATTEMPTS = 40
    private const val END_RETRY_MS = 200L

    private class Waiting(
        val number: String,
        val patterns: Set<String>,
        val since: Long,
    )

    /** Guarded by itself. */
    private val waiting = mutableListOf<Waiting>()

    @Volatile private var ended: Waiting? = null

    internal var clock: () -> Long = SystemClock::elapsedRealtime
    internal var endCall: (Context, String) -> Boolean = BlockedCallEnder::afterBlock
    internal var isContact: (Context, String) -> Boolean = { context, number -> SpamHeuristics.isInContacts(context, number) }
    internal var simLookupWaits = SpamRepository.SIM_LOOKUP_WAITS

    fun ready(context: Context): Boolean = PERMISSIONS.all { CallShieldPermissions.isPermissionGranted(context, it) }

    /** A screened call is about to ring. [matchSource] names the allow rule that let it, and every one of those beats a name. */
    fun onCallLetThrough(
        number: String,
        matchSource: String,
        prefs: Preferences,
    ) {
        val patterns = prefs[SpamRepository.KEY_CNAP_BLOCK_PATTERNS].orEmpty()
        val now = clock()
        synchronized(waiting) {
            waiting.removeAll { it.number == number || now - it.since >= RINGING_MS }
            if (matchSource.isEmpty() && patterns.isNotEmpty()) waiting += Waiting(number, patterns, now)
        }
    }

    /** Whether the last call from [number] was ended here, so nothing asks about it afterwards. */
    fun hungUpOn(number: String): Boolean = ended?.let { it.number == number && clock() - it.since < RINGING_MS } == true

    fun onNotificationPosted(
        context: Context,
        sbn: StatusBarNotification,
        scope: CoroutineScope,
    ) {
        val now = clock()
        val fresh =
            synchronized(waiting) {
                waiting.removeAll { now - it.since >= RINGING_MS }
                waiting.toList()
            }
        if (fresh.isEmpty()) return
        val name = ringingName(sbn) ?: return
        val calls = fresh.filter { RegionRules.matchesPresentedName(name, it.patterns) }
        if (calls.isEmpty() || !isPhoneApp(context, sbn.packageName)) return
        if (!synchronized(waiting) { waiting.removeAll(calls) }) return
        scope.launch {
            try {
                val hungUp = hangUp(context.applicationContext, calls) ?: return@launch
                // The others haven't shown their own name yet.
                synchronized(waiting) { waiting += calls.filter { call -> call !== hungUp && waiting.none { it.number == call.number } } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't end a call with a blocked name", e)
            }
        }
    }

    /** Ends and logs the one of [calls] that's ringing, and returns it. Null when none was ended. */
    private suspend fun hangUp(
        context: Context,
        calls: List<Waiting>,
    ): Waiting? {
        // With contacts not trusted they're screened like anyone, and the name shown is the one the user gave them.
        val strangers = calls.filterNot { isContact(context, it.number) }
        if (strangers.isEmpty()) return null
        repeat(END_ATTEMPTS) {
            if (!isRinging(context)) return null
            val call = strangers.firstOrNull { endCall(context, it.number) }
            if (call != null) {
                ended = call
                val repository = SpamRepository.getInstance(context)
                val loggedAt = System.currentTimeMillis()
                repository.logBlockedCall(number = call.number, matchReason = MATCH_SOURCE, timestamp = loggedAt)
                repository.awaitCallSim(loggedAt, simLookupWaits)
                return call
            }
            delay(END_RETRY_MS)
        }
        return null
    }

    /** The name on a phone app's ringing call, or null for another notification or a caller shown by number. */
    private fun ringingName(sbn: StatusBarNotification): String? {
        val notification = sbn.notification ?: return null
        if (notification.category != Notification.CATEGORY_CALL) return null
        val type = notification.extras?.getInt(SeniorVoipCalls.EXTRA_CALL_TYPE, 0) ?: 0
        if (type != 0 && type != SeniorVoipCalls.CALL_TYPE_INCOMING) return null
        return SeniorVoipCalls
            .callerName(sbn)
            ?.filterNot { it.category == CharCategory.FORMAT }
            ?.takeIf { name -> name.any(Char::isLetter) }
    }

    private fun isPhoneApp(
        context: Context,
        packageName: String,
    ): Boolean =
        packageName == context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage ||
            context.packageManager.checkPermission(IN_CALL_PERMISSION, packageName) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    private fun isRinging(context: Context): Boolean =
        try {
            context.getSystemService(TelephonyManager::class.java)?.callState == TelephonyManager.CALL_STATE_RINGING
        } catch (_: SecurityException) {
            false
        }

    internal fun resetForTests() {
        synchronized(waiting) { waiting.clear() }
        ended = null
        clock = SystemClock::elapsedRealtime
        endCall = BlockedCallEnder::afterBlock
        isContact = { context, number -> SpamHeuristics.isInContacts(context, number) }
        simLookupWaits = SpamRepository.SIM_LOOKUP_WAITS
    }
}
